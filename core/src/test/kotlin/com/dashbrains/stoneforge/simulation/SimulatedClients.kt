package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import java.util.concurrent.CompletableFuture

private const val CALL_TIMEOUT_MILLIS = 4_000L
private const val RETRY_DELAY_MILLIS = 100L
private const val FILLER_COUNT = 20
private const val MAX_THINK_TIME_MILLIS = 1_000L

/** Clients that issue random calls, follow leader hints and record what they observe. */
internal class SimulatedClients(private val cluster: SimulatedCluster, clientCount: Int) {

    val history = mutableListOf<Call>()

    private val loop = cluster.loop
    private val random = cluster.random
    private val keys = listOf("a", "b", "c").map(Bytes::ofUtf8)
    private val end = Bytes.ofUtf8("d")
    private var stepCount = 0L
    private var valueCount = 0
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
        cluster.await(cluster.awaitLeader().replica.write(Write(filler)))
    }

    fun stop() {
        stopping = true
    }

    /** Records one last read of all keys the clients use, so that the checker sees the final data as well. */
    fun readEverything() {
        val request = Request.ReadPage(Scan(keys.first(), end, limit = 1_000))
        val leader = cluster.awaitLeader()
        val call = Call(request, start = stepCount++)

        call.response = cluster.await(leader.replica.scan(request.scan))
        call.end = stepCount++
        history += call
    }

    private fun issueNext() {
        loop.after(random.nextLong(MAX_THINK_TIME_MILLIS)) {
            if (!stopping) attempt(randomRequest(), cluster.nodeIds.random())
        }
    }

    private fun attempt(request: Request, nodeId: String) {
        val replica = cluster.node(nodeId)?.replica
        if (replica == null) {
            retry(request, cluster.nodeIds.random())
            return
        }

        val call = Call(request, start = stepCount++)
        history += call
        var settled = false

        val future: CompletableFuture<out Any?> = when (request) {
            is Request.Get -> replica.get(request.key)
            is Request.ReadPage -> replica.scan(request.scan)
            is Request.Apply -> replica.write(request.write)
        }
        future.whenComplete { response, failure ->
            if (settled) return@whenComplete
            settled = true

            if (failure == null) {
                call.response = response
                call.end = stepCount++
                issueNext()
            } else {
                afterFailure(call, failure)
            }
        }

        // A crashed or isolated node may never answer.
        loop.after(CALL_TIMEOUT_MILLIS) {
            if (!settled) {
                settled = true
                giveUp(call)
            }
        }
    }

    private fun afterFailure(call: Call, failure: Throwable) = when (failure) {
        is StoreException.NotLeader -> {
            history -= call
            retry(call.request, failure.leaderId ?: cluster.nodeIds.random())
        }
        is StoreException.Unavailable -> {
            history -= call
            retry(call.request, cluster.nodeIds.random())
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

    private fun retry(request: Request, nodeId: String) {
        loop.after(RETRY_DELAY_MILLIS) { if (!stopping) attempt(request, nodeId) }
    }

    private fun randomRequest(): Request = when (random.nextInt(10)) {
        0, 1, 2 -> Request.Get(keys.random())
        3 -> Request.ReadPage(Scan(keys.first(), end, limit = 1 + random.nextInt(keys.size)))
        4, 5, 6 -> Request.Apply(Write(listOf(Mutation.Put(keys.random(), newValue()))))
        7 -> Request.Apply(Write(listOf(Mutation.Delete(keys.random()))))
        8 -> newValue().let { value -> Request.Apply(Write(keys.map { Mutation.Put(it, value) })) }
        else -> Request.Apply(
            Write(listOf(Mutation.Put(keys.random(), newValue())), listOf(Condition(keys.random(), lastSeenValue()))),
        )
    }

    /** Values are unique, so a read identifies the write it saw. */
    private fun newValue(): Bytes = Bytes.ofUtf8("v${valueCount++}")

    private fun lastSeenValue(): Bytes? = history.lastOrNull { it.request is Request.Get && it.end != null }?.response as Bytes?

    private fun <T> List<T>.random(): T = this[random.nextInt(size)]
}
