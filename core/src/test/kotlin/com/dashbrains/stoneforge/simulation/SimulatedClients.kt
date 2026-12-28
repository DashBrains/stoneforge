package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.RandomRequests
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.history.execute

/** A running node answers every call sooner. */
private const val CALL_TIMEOUT_MILLIS = 8_500L
private const val BEST_EFFORT_TIMEOUT_MILLIS = 1_100L

/** The node waits once for the place of the range and once for an answer. */
private const val REMOTE_BEST_EFFORT_TIMEOUT_MILLIS = 2_200L
private const val RETRY_DELAY_MILLIS = 100L
private const val FILLER_COUNT = 20
private const val MAX_THINK_TIME_MILLIS = 1_000L
private const val SLOW_MESSAGE_MILLIS = 500L

/** Clients that send random calls to random nodes and record what they observe. */
internal class SimulatedClients(
    private val cluster: SimulatedCluster,
    clientCount: Int,
    /** Where the clients split ranges, at random moments. */
    splitKeys: List<Bytes> = emptyList(),
) {

    /** The calls that must be linearizable. */
    val history = mutableListOf<Call>()

    /** How many reads were answered that may return outdated data. */
    var weakReadCount = 0
        private set

    /** How many of them needed an answer from another node after the faults had ended. */
    var remoteWeakReadCountWhileHealthy = 0
        private set

    /**
     * Set this while every range has a leader and there are no faults. A best-effort read then promises as much as a
     * strong one, and an eventual read always finds a node that can answer it.
     */
    var isClusterHealthy = false

    private val loop = cluster.loop
    private val random = cluster.random
    private val requests = RandomRequests(random, splitKeys = splitKeys)
    private var stopping = false
    private var readsOnSlowNode = 0

    init {
        storeFiller()
        repeat(clientCount) { issueNext() }
        readTwiceOnSlowNode()
    }

    /**
     * Stores entries that no client reads, in front of those they use. A node that fetches the data
     * gets one entry per message, so other writes land between the start and the end of a transfer.
     */
    private fun storeFiller() {
        val filler = (100 until 100 + FILLER_COUNT).map { Mutation.Put(Bytes.ofUtf8("$it"), Bytes.ofUtf8("filler")) }

        for (range in cluster.ranges) {
            cluster.awaitLeader(range)
            val own = filler.filter { it.key in range }
            if (own.isNotEmpty()) cluster.await(cluster.runningNodes.random().store.write(Write(own)))
        }
    }

    fun stop() {
        stopping = true
    }

    /** Records one last read of all keys the clients use, so that the checker sees the final data as well. */
    fun readEverything() {
        var start: Bytes? = requests.keys.first()

        while (start != null) {
            val request = requests.readAll(start)
            val call = Call(request, start = loop.historyStep())
            val page = cluster.await(cluster.runningNodes.random().store.scan(request.scan))

            call.response = page
            call.end = loop.historyStep()
            history += call
            start = page.nextKey
        }
    }

    /**
     * Reads one key twice on a node that gets its messages late. Another node acknowledges a write of
     * the key in between. Only the first read may use the first answer from the leader, and the
     * random calls are too far apart to notice when the second one does as well.
     */
    private fun readTwiceOnSlowNode() {
        loop.after(1_000 + random.nextLong(5_000)) {
            if (stopping || cluster.messageFaultRate == 0.0) return@after

            val nodes = cluster.runningNodes.filter { it.started.isDone }
            if (nodes.size >= 2) {
                val slow = nodes.random()
                val other = nodes.filter { it != slow }.random()
                val key = requests.keys.random()
                val value = Bytes.ofUtf8("slow ${readsOnSlowNode++}")

                cluster.extraDelayMillis = { _, to -> if (to == slow.id) SLOW_MESSAGE_MILLIS else 0 }
                loop.after(SLOW_MESSAGE_MILLIS + 100) { cluster.extraDelayMillis = { _, _ -> 0 } }

                executeOnce(slow, Request.Get(key))
                loop.after(30) {
                    executeOnce(other, Request.Apply(Write(listOf(Mutation.Put(key, value))))) { executeOnce(slow, Request.Get(key)) }
                }
            }
            readTwiceOnSlowNode()
        }
    }

    /** Records one strong call on [node] and leaves out what had no effect. */
    private fun executeOnce(node: SimulatedNode, request: Request, onAnswer: () -> Unit = {}) {
        if (!node.isServing) return
        val call = Call(request, start = loop.historyStep())
        // A read that never gets an answer, because its node loses power, says nothing.
        if (!request.isRead) history += call

        node.store.execute(request, Consistency.STRONG).whenComplete { answer, failure ->
            if (failure == null) {
                if (request.isRead) history += call
                call.response = answer
                call.end = loop.historyStep()
                onAnswer()
            } else if (failure is StoreException.Unavailable) {
                history -= call
            }
        }
    }

    private fun issueNext() {
        loop.after(random.nextLong(MAX_THINK_TIME_MILLIS)) {
            if (!stopping) attempt(nextCall(), Consistency.entries.random())
        }
    }

    /** Some reads ask for many keys at once. Each of them must be explained like a read of its own. */
    private fun nextCall(): List<Request> {
        val request = requests.next(lastSeenValue())
        if (request !is Request.Get || random.nextBoolean()) return listOf(request)

        return List(2 + random.nextInt(3)) { Request.Get(requests.keys.random()) }
    }

    private fun attempt(requests: List<Request>, consistency: Consistency) {
        val node = cluster.node(cluster.nodeIds.random())?.takeIf { it.started.isDone } ?: return retry(requests, consistency)
        val isStrong = !requests.first().isRead || consistency == Consistency.STRONG || (consistency == Consistency.BEST_EFFORT && isClusterHealthy)

        if (isStrong) attemptStrong(node, requests, consistency) else attemptWeak(node, requests, consistency)
    }

    /** Sends [requests] as one call, and gives [onEnd] the answer to each of them or the failure of the call. */
    private fun SimulatedNode.execute(requests: List<Request>, consistency: Consistency, onEnd: (List<Any?>?, Throwable?) -> Unit) {
        if (requests.size == 1) {
            store.execute(requests.single(), consistency).whenComplete { answer, failure -> onEnd(if (failure == null) listOf(answer) else null, failure) }
        } else {
            store.getMany(requests.map { (it as Request.Get).key }, consistency).whenComplete(onEnd)
        }
    }

    /**
     * A read that accepts outdated data shows data that some node held. A node that holds the keys itself answers without
     * waiting for the cluster. The other nodes ask those, which can fail during faults but not in a healthy cluster.
     */
    private fun attemptWeak(node: SimulatedNode, requests: List<Request>, consistency: Consistency) {
        if (requests.all { node.servesItself(it.firstKey) }) return attemptWeakOnHolder(node, requests, consistency)

        val mustAnswer = isClusterHealthy
        var settled = false
        node.execute(requests, consistency) { values, failure ->
            if (settled) return@execute
            settled = true
            if (values != null) {
                if (values.isEmpty() || values.size > requests.size) fail("weak read returned an invalid prefix")
                // A read can complete inside the Raft task that made its answer visible.
                // ReplicaAgreement records that task's state when the task returns.
                loop.after(0) { requireExplained(node, requests.zip(values), consistency) }
                weakReadCount++
                if (mustAnswer) remoteWeakReadCountWhileHealthy++
            } else if (failure !is StoreException.Unavailable || mustAnswer) {
                fail("a $consistency read on ${node.id} failed", failure)
            }
            issueNext()
        }

        loop.after(if (consistency == Consistency.BEST_EFFORT) REMOTE_BEST_EFFORT_TIMEOUT_MILLIS else CALL_TIMEOUT_MILLIS) {
            if (!settled) {
                check(!node.isServing) { "${node.id} did not answer a $consistency read in time" }
                settled = true
                issueNext()
            }
        }
    }

    private fun attemptWeakOnHolder(node: SimulatedNode, requests: List<Request>, consistency: Consistency) {
        val holders = requests.map { request -> request to node.replicas.all.first { request.firstKey in it.range } }
        val mustAnswer = isClusterHealthy
        var answers: List<Any?>? = null
        var failure: Throwable? = null
        node.execute(requests, consistency) { values, cause ->
            answers = values
            failure = cause
        }

        fun requireAnswers(hasMoved: Boolean) {
            if (!node.isServing || hasMoved && !mustAnswer && failure is StoreException.Unavailable) return

            val received = checkNotNull(answers) { "$consistency read on ${node.id} got no answer: $failure" }
            val isComplete = received.size == requests.size || hasMoved && !mustAnswer && received.isNotEmpty()
            check(isComplete) { "$consistency read on ${node.id} got ${received.size} answers to $requests" }
            requireExplained(node, requests.zip(received), consistency)
            weakReadCount++
        }

        loop.after(if (consistency == Consistency.EVENTUAL) 0 else BEST_EFFORT_TIMEOUT_MILLIS) {
            // The read goes on elsewhere if a split moved a key meanwhile, or if the range left the node. It waits once more there.
            val hasMoved = holders.any { (request, holder) -> !holder.canServe || request.firstKey !in holder.range }
            if (answers == null && hasMoved) {
                loop.after(REMOTE_BEST_EFFORT_TIMEOUT_MILLIS - BEST_EFFORT_TIMEOUT_MILLIS) { requireAnswers(hasMoved = true) }
            } else {
                requireAnswers(hasMoved)
            }
            issueNext()
        }
    }

    private fun requireExplained(node: SimulatedNode, answers: List<Pair<Request, Any?>>, consistency: Consistency) {
        for ((request, answer) in answers) {
            check(cluster.agreement.explains(request, answer)) { "$consistency read on ${node.id}: no node held the answer $answer to $request" }
        }
    }

    private fun attemptStrong(node: SimulatedNode, requests: List<Request>, consistency: Consistency) {
        val calls = requests.map { Call(it, start = loop.historyStep()) }
        history += calls
        var settled = false

        node.execute(requests, consistency) { answers, failure ->
            if (settled) return@execute
            settled = true

            if (answers == null) {
                afterFailure(calls, consistency, checkNotNull(failure))
            } else {
                calls.zip(answers) { call, answer ->
                    call.response = answer
                    call.end = loop.historyStep()
                }
                // The answer ends before the first range that has none. A single range next to the one with the nodes answers these few keys together.
                val isComplete = answers.size == calls.size || node.replicas.locations.all.size > 2 && answers.isNotEmpty()
                if (isComplete) giveUp(calls.drop(answers.size)) else fail("got ${answers.size} answers to $requests")
            }
        }

        loop.after(CALL_TIMEOUT_MILLIS) {
            if (!settled) {
                check(!node.isServing) { "${node.id} did not answer $requests in time" }
                settled = true
                giveUp(calls)
            }
        }
    }

    private val SimulatedNode.isServing: Boolean get() = alive && isRunning

    private val Request.firstKey: Bytes get() = if (this is Request.ReadPage) scan.start else (this as Request.Get).key

    private val Request.isRead: Boolean get() = this is Request.Get || this is Request.ReadPage

    private fun afterFailure(calls: List<Call>, consistency: Consistency, failure: Throwable) = when (failure) {
        is StoreException.Unavailable -> {
            history -= calls.toSet()
            retry(calls.map { it.request }, consistency)
        }
        is StoreException.OutcomeUnknown -> giveUp(calls)
        else -> fail("a call failed with something other than a StoreException", failure)
    }

    /** Throws from the event loop, because a future would swallow a failure in its callback. */
    private fun fail(message: String, cause: Throwable? = null) = loop.after(0) { throw AssertionError(message, cause) }

    /** Leaves a write or split open in the history, because it may still take effect. A lost read has no effect. */
    private fun giveUp(calls: List<Call>) {
        history -= calls.filter { it.request.isRead }.toSet()
        issueNext()
    }

    private fun retry(requests: List<Request>, consistency: Consistency) {
        loop.after(RETRY_DELAY_MILLIS) { if (!stopping) attempt(requests, consistency) }
    }

    private fun lastSeenValue(): Bytes? = history.lastOrNull { it.request is Request.Get && it.end != null }?.response as Bytes?

    private fun <T> List<T>.random(): T = this[random.nextInt(size)]
}
