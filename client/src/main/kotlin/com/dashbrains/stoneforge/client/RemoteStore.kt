package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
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

/**
 * A store on a cluster of servers. It finds the leader and follows it when it changes.
 *
 * A call that had no effect is repeated until [timeout] has passed. It then fails with
 * [StoreException.Unavailable]. A write that may have reached a server is never repeated, and
 * fails with [StoreException.OutcomeUnknown].
 *
 * [servers] maps the ID of every node to the address where it serves clients.
 */
class RemoteStore(
    servers: Map<String, InetSocketAddress>,
    private val timeout: Duration = Duration.ofSeconds(10),
) : KeyValueStore, AutoCloseable {

    init {
        require(servers.isNotEmpty()) { "a store needs at least one server" }
    }

    private val connections = servers.mapValues { (_, address) -> ServerConnection(address) }
    private val nodeIds = servers.keys.toList()
    private val timer = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "stoneforge-client").apply { isDaemon = true }
    }

    /** The node to ask first. A wrong guess costs one more request. */
    @Volatile
    private var likelyLeader = nodeIds.first()

    override fun get(key: Bytes): CompletableFuture<Bytes?> {
        val request = StoreProtocol.getRequest(key)

        return Call(isWrite = false, { it.get(request) }) { response ->
            if (response.hasFailure()) throw StoreProtocol.exception(response.failure)
            StoreProtocol.value(response)
        }.start()
    }

    override fun scan(scan: Scan): CompletableFuture<ScanPage> {
        val request = StoreProtocol.scanRequest(scan)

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

        /** A frozen server must leave a read enough time to ask the others. A write gets only one attempt. */
        private val attemptNanos = if (isWrite) timeout.toNanos() else timeout.toNanos() / 3

        fun start(): CompletableFuture<T> {
            attempt(likelyLeader)

            return result
        }

        private fun attempt(nodeId: String) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) {
                result.completeExceptionally(StoreException.Unavailable(lastFailure))
                return
            }

            // Sending only on an open connection keeps a write to a dead server from having an unknown outcome.
            val stub = connections[nodeId]?.openStub() ?: return retryAt(nodeAfter(nodeId))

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

            likelyLeader = nodeId
            result.complete(value)
        }

        private fun afterFailure(nodeId: String, failure: StoreException) {
            lastFailure = failure

            when (failure) {
                is StoreException.NotLeader -> retryAt(failure.leaderId?.takeIf { it in connections } ?: nodeAfter(nodeId))
                is StoreException.Unavailable -> retryAt(nodeAfter(nodeId))
                is StoreException.OutcomeUnknown -> result.completeExceptionally(failure)
            }
        }

        private fun afterLostAnswer(nodeId: String, cause: Throwable) {
            lastFailure = cause

            if (isWrite) {
                likelyLeader = nodeAfter(nodeId)
                result.completeExceptionally(StoreException.OutcomeUnknown(cause))
            } else {
                retryAt(nodeAfter(nodeId))
            }
        }

        private fun retryAt(nodeId: String) {
            likelyLeader = nodeId

            try {
                timer.schedule({ attempt(nodeId) }, RETRY_DELAY_MILLIS, TimeUnit.MILLISECONDS)
            } catch (closed: RejectedExecutionException) {
                result.completeExceptionally(StoreException.Unavailable(closed))
            }
        }
    }

    private fun nodeAfter(nodeId: String): String = nodeIds[(nodeIds.indexOf(nodeId) + 1) % nodeIds.size]
}
