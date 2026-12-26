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
private const val RETRY_DELAY_MILLIS = 100L
private const val FILLER_COUNT = 20
private const val MAX_THINK_TIME_MILLIS = 1_000L

/** Clients that send random calls to random nodes and record what they observe. */
internal class SimulatedClients(private val cluster: SimulatedCluster, clientCount: Int) {

    /** The calls that must be linearizable. */
    val history = mutableListOf<Call>()

    /** How many reads were answered that may return outdated data. */
    var weakReadCount = 0
        private set

    /** Set this while the cluster has a leader and no faults. A best-effort read then promises as much as a strong one. */
    var isBestEffortStrong = false

    private val loop = cluster.loop
    private val random = cluster.random
    private val requests = RandomRequests(random)
    private var stepCount = 0L
    private var stopping = false

    init {
        storeFiller()
        repeat(clientCount) { issueNext() }
    }

    /**
     * Stores entries that no client reads, in front of those they use. A node that fetches the data
     * gets one entry per message, so other writes land between the start and the end of a transfer.
     */
    private fun storeFiller() {
        val filler = (100 until 100 + FILLER_COUNT).map { Mutation.Put(Bytes.ofUtf8("$it"), Bytes.ofUtf8("filler")) }
        cluster.awaitLeader()
        cluster.await(cluster.runningNodes.random().replica.write(Write(filler)))
    }

    fun stop() {
        stopping = true
    }

    /** Records one last read of all keys the clients use, so that the checker sees the final data as well. */
    fun readEverything() {
        val request = requests.readEverything
        val call = Call(request, start = stepCount++)

        call.response = cluster.await(cluster.runningNodes.random().replica.scan(request.scan))
        call.end = stepCount++
        history += call
    }

    private fun issueNext() {
        loop.after(random.nextLong(MAX_THINK_TIME_MILLIS)) {
            if (!stopping) attempt(requests.next(lastSeenValue()), Consistency.entries.random())
        }
    }

    private fun attempt(request: Request, consistency: Consistency) {
        val node = cluster.node(cluster.nodeIds.random()) ?: return retry(request, consistency)
        val isStrong = request is Request.Apply || consistency == Consistency.STRONG || (consistency == Consistency.BEST_EFFORT && isBestEffortStrong)

        if (isStrong) attemptStrong(node, request, consistency) else attemptWeak(node, request, consistency)
    }

    /** A read that accepts outdated data never waits for the cluster, and still shows data that some node held. */
    private fun attemptWeak(node: SimulatedCluster.Node, request: Request, consistency: Consistency) {
        val answer = node.replica.execute(request, consistency)

        loop.after(if (consistency == Consistency.EVENTUAL) 0 else BEST_EFFORT_TIMEOUT_MILLIS) {
            if (node.isServing) {
                check(answer.isDone && !answer.isCompletedExceptionally) { "$consistency read on ${node.id} got no answer: $answer" }
                check(cluster.agreement.explains(request, answer.join())) { "$consistency read on ${node.id}: no node held ${answer.join()}" }
                weakReadCount++
            }
            issueNext()
        }
    }

    private fun attemptStrong(node: SimulatedCluster.Node, request: Request, consistency: Consistency) {
        val call = Call(request, start = stepCount++)
        history += call
        var settled = false

        node.replica.execute(request, consistency).whenComplete { response, failure ->
            if (settled) return@whenComplete
            settled = true

            if (failure == null) {
                call.response = response
                call.end = stepCount++
                issueNext()
            } else {
                afterFailure(call, consistency, failure)
            }
        }

        loop.after(CALL_TIMEOUT_MILLIS) {
            if (!settled) {
                check(!node.isServing) { "${node.id} did not answer $request in time" }
                settled = true
                giveUp(call)
            }
        }
    }

    private val SimulatedCluster.Node.isServing: Boolean get() = alive && replica.isRunning

    private fun afterFailure(call: Call, consistency: Consistency, failure: Throwable) = when (failure) {
        is StoreException.Unavailable -> {
            history -= call
            retry(call.request, consistency)
        }
        is StoreException.OutcomeUnknown -> giveUp(call)
        // Thrown from the event loop, because a future would swallow it here.
        else -> loop.after(0) { throw AssertionError("a call failed with something other than a StoreException", failure) }
    }

    /** Leaves a write open in the history, because it may still take effect. A lost read has no effect. */
    private fun giveUp(call: Call) {
        if (call.request !is Request.Apply) history -= call
        issueNext()
    }

    private fun retry(request: Request, consistency: Consistency) {
        loop.after(RETRY_DELAY_MILLIS) { if (!stopping) attempt(request, consistency) }
    }

    private fun lastSeenValue(): Bytes? = history.lastOrNull { it.request is Request.Get && it.end != null }?.response as Bytes?

    private fun <T> List<T>.random(): T = this[random.nextInt(size)]
}
