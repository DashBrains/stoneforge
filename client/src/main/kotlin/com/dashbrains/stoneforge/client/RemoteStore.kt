package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.client.proto.StoreGrpc
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

private const val RETRY_DELAY_MILLIS = 50L

/** A server needs about a second before it answers a best-effort read from its own data. */
private const val MIN_READ_ATTEMPT_MILLIS = 1_500L

/**
 * A store on a cluster of servers. Every server accepts every call, so it stays with one server and
 * moves on to the next one when that server cannot answer.
 *
 * A call that had no effect is repeated until [timeout] has passed. It then fails with
 * [StoreException.Unavailable]. A write that may have reached a server is never repeated, and
 * fails with [StoreException.OutcomeUnknown].
 *
 * [servers] maps node IDs to the addresses where the nodes serve clients. The store asks the first one
 * first. It can use only the servers listed here.
 */
class RemoteStore(
    servers: Map<String, InetSocketAddress>,
    private val timeout: Duration = Duration.ofSeconds(10),
) : KeyValueStore, AutoCloseable {

    init {
        require(servers.isNotEmpty()) { "a store needs at least one server" }
    }

    internal val connections = servers.mapValues { (_, address) -> ServerConnection(address) }
    private val nodeIds = servers.keys.toList()
    private val timer = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "stoneforge-client").apply { isDaemon = true }
    }

    /** The node that the next call asks first. */
    @Volatile
    private var preferredNode = nodeIds.first()

    override fun get(key: Bytes, consistency: Consistency): CompletableFuture<Bytes?> {
        val request = StoreProtocol.getRequest(key, consistency)

        return Call(isWrite = false, { it.get(request) }) { response ->
            if (response.hasFailure()) throw StoreProtocol.exception(response.failure)
            StoreProtocol.value(response)
        }.start()
    }

    override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> {
        require(keys.isNotEmpty()) { "a read needs at least one key" }

        // One value is a complete answer. The protocol has no request for several keys yet.
        return get(keys.first(), consistency).thenApply(::listOf)
    }

    override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> {
        val request = StoreProtocol.scanRequest(scan, consistency)

        return Call(isWrite = false, { it.scan(request) }) { response ->
            if (response.hasFailure()) throw StoreProtocol.exception(response.failure)
            StoreProtocol.page(response)
        }.start()
    }

    override fun write(write: Write): CompletableFuture<WriteResult> {
        val request = StoreProtocol.writeRequest(write)

        return Call(isWrite = true, { it.write(request) }) { response ->
            if (response.hasFailure()) throw StoreProtocol.exception(response.failure)
            StoreProtocol.result(response)
        }.start()
    }

    /** Closes the connections. Calls that still run fail. */
    override fun close() {
        connections.values.forEach(ServerConnection::close)
        timer.shutdown()
    }

    /** One call by the application, which can take several attempts. [decode] throws the failure a server answered with. */
    private inner class Call<R, T>(
        private val isWrite: Boolean,
        private val send: (StoreGrpc.StoreFutureStub) -> ListenableFuture<R>,
        private val decode: (R) -> T,
    ) {
        private val deadline = System.nanoTime() + timeout.toNanos()
        private val result = CompletableFuture<T>()
        private var lastFailure: Throwable? = null
        private var attemptStart = 0L

        /** A frozen server must leave a read enough time to ask the others. A write gets only one attempt. */
        private val attemptNanos =
            if (isWrite) timeout.toNanos() else maxOf(timeout.toNanos() / 3, TimeUnit.MILLISECONDS.toNanos(MIN_READ_ATTEMPT_MILLIS))

        fun start(): CompletableFuture<T> {
            attempt(preferredNode)

            return result
        }

        private fun attempt(nodeId: String) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) {
                result.completeExceptionally(StoreException.Unavailable(lastFailure))
                return
            }

            attemptStart = System.nanoTime()
            // Sending only on an open connection keeps a write to a dead server from having an unknown outcome.
            val stub = connections.getValue(nodeId).openStub() ?: return retryAfter(nodeId)

            Futures.addCallback(
                send(stub.withDeadlineAfter(minOf(remaining, attemptNanos), TimeUnit.NANOSECONDS)),
                object : FutureCallback<R> {
                    override fun onSuccess(response: R) = finish(nodeId, response)

                    override fun onFailure(cause: Throwable) = afterLostAnswer(nodeId, cause)
                },
                MoreExecutors.directExecutor(),
            )
        }

        private fun finish(nodeId: String, response: R) {
            val value = try {
                decode(response)
            } catch (failure: StoreException) {
                return afterFailure(nodeId, failure)
            }

            preferredNode = nodeId
            result.complete(value)
        }

        private fun afterFailure(nodeId: String, failure: StoreException) {
            lastFailure = failure

            when (failure) {
                is StoreException.Unavailable -> if (canFinishAnotherAttempt()) {
                    retryAfter(nodeId)
                } else {
                    preferredNode = nodeAfter(nodeId)
                    result.completeExceptionally(failure)
                }
                is StoreException.OutcomeUnknown -> {
                    // The server may have lost the others.
                    preferredNode = nodeAfter(nodeId)
                    result.completeExceptionally(failure)
                }
            }
        }

        /**
         * A server without a leader holds a call for seconds before it gives up. Sending a write to the
         * next one with less time left than that would turn "no effect" into an unknown outcome.
         */
        private fun canFinishAnotherAttempt(): Boolean {
            val now = System.nanoTime()

            return !isWrite || deadline - now > now - attemptStart
        }

        private fun afterLostAnswer(nodeId: String, cause: Throwable) {
            lastFailure = cause

            if (isWrite) {
                preferredNode = nodeAfter(nodeId)
                result.completeExceptionally(StoreException.OutcomeUnknown(cause))
            } else {
                retryAfter(nodeId)
            }
        }

        private fun retryAfter(failedNode: String) {
            val nodeId = nodeAfter(failedNode)
            preferredNode = nodeId

            try {
                timer.schedule({ attempt(nodeId) }, RETRY_DELAY_MILLIS, TimeUnit.MILLISECONDS)
            } catch (closed: RejectedExecutionException) {
                result.completeExceptionally(StoreException.Unavailable(closed))
            }
        }
    }

    private fun nodeAfter(nodeId: String): String = nodeIds[(nodeIds.indexOf(nodeId) + 1) % nodeIds.size]
}
