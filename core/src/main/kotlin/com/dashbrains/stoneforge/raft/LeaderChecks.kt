package com.dashbrains.stoneforge.raft

import io.microraft.exception.LaggingCommitIndexException
import java.time.Duration
import java.util.Random

/** How long the newest check may go without an answer before the next one starts. */
private const val ANSWER_TICKS = 10

/** Keep this short. MicroRaft holds on to a wait until its time is over, even if the log got there long before. */
private val LOG_WAIT = Duration.ofMillis(100)

/** A read that waits until this node's own data is current. */
internal interface WaitingRead {

    /** The data now holds every write that was acknowledged before the read joined. The read no longer waits. */
    fun onCurrent()

    /** A check that the read could have used failed. The read still waits, and hears of no further failure. */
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

    /** By the ID of the request. A late answer still counts, or a slow leader would never serve a read. */
    private val unanswered = mutableMapOf<Long, Check>()

    /** The answers that this node's log has not reached yet. Later ones have a higher number and a higher index. */
    private val answered = ArrayDeque<Answer>()

    private var newestId = 0L
    private var newestNumber = 0L

    /** The highest number of a failed check. The reads that could have used it know. */
    private var failedNumber = 0L
    private var isAwaitingLog = false

    /** Why the last check failed, unless a later one was answered. */
    var lastFailure: Throwable? = null
        private set

    /** The newest check, while it has no answer. */
    private val running: Check? get() = unanswered[newestId]

    private val newestAnswer: Long get() = answered.lastOrNull()?.number ?: 0

    fun join(read: WaitingRead) {
        waiting[read] = newestNumber + 1
        checkForNewReads()
    }

    /** Ends the wait of a [read] that needs no answer anymore. */
    fun leave(read: WaitingRead) {
        waiting.remove(read)
        if (waiting.isEmpty()) dropUnused()
    }

    fun onTick() {
        dropUnused()
        val newest = running
        newest?.let { it.ticks++ }
        val isAnswerLikely = newest != null && newest.ticks < ANSWER_TICKS && newest.leader == raft.leaderId
        val needsAnswer = (waiting.lastEntry()?.value ?: 0) > newestAnswer

        if (needsAnswer && !isAnswerLikely) startCheck()
    }

    /** Takes the leader's answer to the request [id]. The network can repeat it, and only the first one counts. */
    fun onIndex(id: Long, index: Long) {
        val check = unanswered.remove(id) ?: return
        lastFailure = null

        // The reads of older checks may use this answer as well.
        unanswered.values.removeIf { it.number < check.number }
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
        val hasNewReads = (waiting.lastEntry()?.value ?: 0) > newestNumber
        if (hasNewReads && running == null) startCheck()
    }

    private fun startCheck() {
        val id = random.nextLong()
        val leader = raft.leaderId
        newestId = id
        unanswered[id] = Check(++newestNumber, leader)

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
        served.forEach(waiting::remove)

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

    /** Tells the reads that wait for check [number] or an older one, unless they have an answer or already know. */
    private fun fail(number: Long, cause: Throwable?) {
        lastFailure = cause
        val knownNumber = maxOf(newestAnswer, failedNumber)
        failedNumber = maxOf(failedNumber, number)

        // From the end, because without a leader every new read fails a check while many old ones wait.
        waiting.sequencedEntrySet().reversed()
            .takeWhile { it.value > knownNumber }
            .filter { it.value <= number }
            .map { it.key }
            .forEach(WaitingRead::onCheckFailed)
    }

    /** Forgets the checks that are older than what every waiting read needs. */
    private fun dropUnused() {
        val firstNeeded = waiting.firstEntry()?.value ?: Long.MAX_VALUE

        unanswered.values.removeIf { it.number < firstNeeded }
        while (answered.isNotEmpty() && answered.first().number < firstNeeded) answered.removeFirst()
    }

    private class Check(val number: Long, val leader: String?) {
        var ticks = 0
    }

    private class Answer(val number: Long, val index: Long)
}
