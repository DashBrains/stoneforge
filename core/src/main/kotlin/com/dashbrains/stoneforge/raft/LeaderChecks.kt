package com.dashbrains.stoneforge.raft

import io.microraft.exception.LaggingCommitIndexException
import java.time.Duration
import java.util.Random

/** Overlap round trips while bounding the number of queries sent to the leader under load. */
private const val MAX_RUNNING_CHECKS = 4

/** How many ticks a check occupies a slot while the leader has not answered. */
private const val ANSWER_TICKS = 10

/** Keep this short. MicroRaft holds on to a wait until its time is over, even if the log got there long before. */
private val LOG_WAIT = Duration.ofMillis(100)

/** A read that waits until this node's own data is current. */
internal interface WaitingRead {

    /** The data now holds every write that was acknowledged before the read joined. The read no longer waits. */
    fun onCurrent()

    /**
     * A check that the read could have used failed, and no other one that runs can serve it. The read
     * still waits, and hears of no further failure.
     */
    fun onCheckFailed()
}

/**
 * Finds out for the reads on this node when its own data is current. A check asks the leader up to
 * which log entry this node must have applied its log, and then waits until it has.
 *
 * All waiting reads share the checks. A read may use only a check that started after the read
 * joined. The answer to an earlier one can miss a write that was acknowledged in between.
 *
 * Everything runs on the replica's executor.
 */
internal class LeaderChecks(
    private val nodeId: String,
    private val raft: LocalRaft,
    private val random: Random,
    private val appliedIndex: () -> Long,
    private val send: (target: String, message: ReplicaMessage) -> Boolean,
) {

    /** The reads in the order they joined, each with the number of the first check that it may use. */
    private val waiting = LinkedHashMap<WaitingRead, Long>()

    /** Those of the [waiting] reads that have not heard of a failed check. */
    private val hopeful = LinkedHashMap<WaitingRead, Long>()

    /** By the ID of the request. A late answer still counts, or a slow leader would never serve a read. */
    private val unanswered = mutableMapOf<Long, Check>()

    /** The answers that this node's log has not reached yet. Later ones have a higher number and a higher index. */
    private val answered = ArrayDeque<Answer>()

    private var newestNumber = 0L
    private var tick = 0L

    /** The highest number of a failed check. */
    private var failedNumber = 0L
    private var isAwaitingLog = false

    /** Why the last check failed, unless a later one was answered. */
    var lastFailure: Throwable? = null
        private set

    private val newestAnswer: Long get() = answered.lastOrNull()?.number ?: 0

    fun join(read: WaitingRead) {
        waiting[read] = newestNumber + 1
        hopeful[read] = newestNumber + 1
        checkForNewReads()
    }

    /** Ends the wait of a [read] that needs no answer anymore. */
    fun leave(read: WaitingRead) {
        val wasFirst = waiting.firstEntry()?.key === read
        waiting.remove(read)
        hopeful.remove(read)
        if (wasFirst) dropUnused()
    }

    fun onTick() {
        tick++
        dropUnused()

        val needed = waiting.lastEntry()?.value ?: return
        if (needed > newestAnswer) tryStartCheck(needed)
    }

    /** Takes the leader's answer to the request [id]. The network can repeat it, and only the first one counts. */
    fun onIndex(id: Long, index: Long) {
        val check = unanswered.remove(id) ?: return
        if (check.number >= failedNumber) lastFailure = null

        // The reads of older checks may use this answer as well.
        unanswered.values.removeIf { it.number < check.number }
        // A later check can reach the leader first and come back with a lower index.
        while (answered.isNotEmpty() && answered.last().index >= index) answered.removeLast()
        answered += Answer(check.number, index)

        release(appliedIndex())
    }

    fun onFailure(id: Long, cause: Throwable? = null) {
        val check = unanswered.remove(id) ?: return
        fail(check.number, cause)
        checkForNewReads()
    }

    /** Reads that a failed check could have served wait for the next tick instead, so that failures cannot cause a busy loop. */
    private fun checkForNewReads() {
        val needed = waiting.lastEntry()?.value ?: return
        if (needed > newestNumber) tryStartCheck(needed)
    }

    private fun tryStartCheck(needed: Long) {
        val running = unanswered.values.filter { it.isRunning }
        if (running.size >= MAX_RUNNING_CHECKS || running.any { it.number >= needed }) return

        val leader = raft.leaderId
        val id = random.nextLong()
        unanswered[id] = Check(++newestNumber, leader, raft.termNumber, expiresAt = tick + ANSWER_TICKS)

        when (leader) {
            null -> onFailure(id)
            nodeId -> raft.confirmLead().whenComplete { confirmed, failure ->
                if (failure == null) onIndex(id, confirmed.commitIndex) else onFailure(id, failure)
            }
            else -> if (!send(leader, ReplicaMessage.ReadIndexRequest(id))) onFailure(id)
        }
    }

    /** Ends the wait of all reads whose answer is not above [applied]. */
    private fun release(applied: Long) {
        var servedNumber = 0L
        while (answered.isNotEmpty() && answered.first().index <= applied) servedNumber = answered.removeFirst().number

        val served = waiting.entries.takeWhile { it.value <= servedNumber }.map { it.key }
        for (read in served) {
            waiting.remove(read)
            hopeful.remove(read)
        }
        if (served.isNotEmpty()) dropUnused()

        // The next request can travel while the reads run.
        checkForNewReads()
        awaitLog()
        served.forEach(WaitingRead::onCurrent)
    }

    /** One wait serves all answers, because the first one has the lowest index. */
    private fun awaitLog() {
        if (isAwaitingLog) return
        val index = answered.firstOrNull()?.index ?: return

        isAwaitingLog = true
        raft.awaitApplied(index, LOG_WAIT).whenComplete { _, failure ->
            isAwaitingLog = false

            when (failure) {
                null -> release(maxOf(index, appliedIndex()))
                is LaggingCommitIndexException -> release(appliedIndex())
                else -> newestAnswer.let { number ->
                    answered.clear()
                    fail(number, failure)
                }
            }
        }
    }

    /** Tells the reads that check [number] could have served, unless an answer or a running check can serve them. */
    private fun fail(number: Long, cause: Throwable?) {
        if (number >= failedNumber) {
            lastFailure = cause
            failedNumber = number
        }

        val newestRunning = unanswered.values.filter { it.isRunning }.maxOfOrNull { it.number } ?: 0
        val newestUseful = maxOf(newestAnswer, newestRunning)

        // From the end, because many old reads can wait for a check that still runs.
        val disappointed = hopeful.sequencedEntrySet().reversed()
            .takeWhile { it.value > newestUseful }
            .filter { it.value <= number }
            .map { it.key }

        disappointed.forEach(hopeful::remove)
        disappointed.forEach(WaitingRead::onCheckFailed)
    }

    /** Forgets the checks that are older than what every waiting read needs. */
    private fun dropUnused() {
        val firstNeeded = waiting.firstEntry()?.value ?: Long.MAX_VALUE

        unanswered.values.removeIf { it.number < firstNeeded }
        while (answered.isNotEmpty() && answered.first().number < firstNeeded) answered.removeFirst()
    }

    /** A late answer still counts, but the check gives up its slot on timeout and when the leader or the term changes. */
    private val Check.isRunning: Boolean
        get() = expiresAt > tick && leader == raft.leaderId && term == raft.termNumber

    private class Check(val number: Long, val leader: String?, val term: Int, val expiresAt: Long)

    private class Answer(val number: Long, val index: Long)
}
