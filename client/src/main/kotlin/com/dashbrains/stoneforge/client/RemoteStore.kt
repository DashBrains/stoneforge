package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import io.grpc.Deadline
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

private const val RETRY_DELAY_MILLIS = 50L

/**
 * A server needs about a second before it answers a best-effort read from its own data. The read can
 * wait as long before that, until the request before it is answered.
 */
private const val MIN_READ_ATTEMPT_MILLIS = 2_500L

/**
 * A store on a cluster of servers. Every server accepts every call, so it stays with one server and
 * moves on to the next one when that server cannot answer.
 *
 * A call that had no effect is repeated until [timeout] has passed. It then fails with
 * [StoreException.Unavailable]. A write that may have reached a server is never repeated, and
 * fails with [StoreException.OutcomeUnknown]. A split is always repeated, because that is harmless. It
 * fails that way only if no attempt succeeds in time and one of them may have reached a server.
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

    private val timer = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "stoneforge-client").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    internal val connections = servers.mapValues { (_, address) -> ServerConnection(address, timer) }
    private val nodeIds = servers.keys.toList()

    /** The node that the next call asks first. */
    @Volatile
    private var preferredNode = nodeIds.first()

    override fun get(key: Bytes, consistency: Consistency): CompletableFuture<Bytes?> =
        Call(Kind.READ, send = { connection, deadline, isShort ->
            // In a shared request, a read with little time left would also cut the time of the others.
            if (isShort) {
                connection.readNow(listOf(key), consistency, deadline)
            } else {
                Futures.transform(connection.readTogether(key, consistency, deadline), { listOf(it) }, MoreExecutors.directExecutor())
            }
        }) { it.single() }.start()

    override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> {
        val prefix = readKeyPrefix(keys)

        return Call(Kind.READ, send = { connection, deadline, _ ->
            connection.readNow(prefix, consistency, deadline)
        }) { it }.start()
    }

    override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> {
        val request = StoreProtocol.scanRequest(scan, consistency)

        return Call(Kind.READ, send = { connection, deadline, _ -> connection.openStub()?.withDeadline(deadline)?.scan(request) }) { response ->
            if (response.hasFailure()) throw StoreProtocol.exception(response.failure)
            StoreProtocol.page(response)
        }.start()
    }

    override fun write(write: Write): CompletableFuture<WriteResult> {
        val request = StoreProtocol.writeRequest(write)

        return Call(Kind.WRITE, send = { connection, deadline, _ -> connection.openStub()?.withDeadline(deadline)?.write(request) }) { response ->
            if (response.hasFailure()) throw StoreProtocol.exception(response.failure)
            StoreProtocol.result(response)
        }.start()
    }

    override fun split(key: Bytes): CompletableFuture<Unit> {
        val request = StoreProtocol.splitRequest(key)

        return Call(Kind.SPLIT, send = { connection, deadline, _ -> connection.openStub()?.withDeadline(deadline)?.split(request) }) { response ->
            if (response.hasFailure()) throw StoreProtocol.exception(response.failure)
        }.start()
    }

    /** Closes the connections. Calls that still run fail. */
    override fun close() {
        connections.values.forEach(ServerConnection::close)
        timer.shutdown()
    }

    /** What a call does decides whether it may be repeated once it can have reached a server. */
    private enum class Kind { READ, WRITE, SPLIT }

    /** One call by the application, which can take several attempts. [decode] throws the failure a server answered with. */
    private inner class Call<R, T>(
        private val kind: Kind,
        private val send: (connection: ServerConnection, deadline: Deadline, isShort: Boolean) -> ListenableFuture<R>?,
        private val decode: (R) -> T,
    ) {
        private val deadline = Deadline.after(timeout.toNanos(), TimeUnit.NANOSECONDS)
        private val result = CompletableFuture<T>()
        private var lastFailure: Throwable? = null
        private var attemptStart = 0L
        private val isWrite = kind == Kind.WRITE

        /** Whether an attempt may have reached a server that gave no clear answer. */
        private var isInDoubt = false

        /** A frozen server must leave a call that can be repeated enough time to ask the others. A write gets only one attempt. */
        private val attemptNanos =
            if (isWrite) timeout.toNanos() else maxOf(timeout.toNanos() / 3, TimeUnit.MILLISECONDS.toNanos(MIN_READ_ATTEMPT_MILLIS))

        fun start(): CompletableFuture<T> {
            attempt(preferredNode)

            return result
        }

        private fun attempt(nodeId: String) {
            val remaining = deadline.timeRemaining(TimeUnit.NANOSECONDS)
            if (remaining <= 0) return giveUp(lastFailure)

            attemptStart = System.nanoTime()
            val limit = if (isWrite) deadline else Deadline.after(attemptNanos, TimeUnit.NANOSECONDS)
            // Sending only on an open connection keeps a write to a dead server from having an unknown outcome.
            val pending = send(connections.getValue(nodeId), deadline.minimum(limit), deadline.isBefore(limit))
                ?: return retryAfter(nodeId)

            Futures.addCallback(
                pending,
                object : FutureCallback<R> {
                    override fun onSuccess(response: R) = finish(nodeId, response)

                    override fun onFailure(cause: Throwable) =
                        if (cause is StoreException) afterFailure(nodeId, cause) else afterLostAnswer(nodeId, cause)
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
            complete { result.complete(value) }
        }

        private fun afterFailure(nodeId: String, failure: StoreException) {
            lastFailure = failure

            when (failure) {
                is StoreException.OutcomeUnknown if kind == Kind.SPLIT -> {
                    isInDoubt = true
                    retryAfter(nodeId)
                }
                is StoreException.Unavailable -> if (canFinishAnotherAttempt()) {
                    retryAfter(nodeId)
                } else {
                    preferredNode = nodeAfter(nodeId)
                    fail(failure)
                }
                is StoreException.OutcomeUnknown -> {
                    // The server may have lost the others.
                    preferredNode = nodeAfter(nodeId)
                    fail(failure)
                }
                // Every server would refuse the write.
                is StoreException.CrossesRanges -> fail(failure)
            }
        }

        /**
         * A server without a leader holds a call for seconds before it gives up. Sending a write to the
         * next one with less time left than that would turn "no effect" into an unknown outcome.
         */
        private fun canFinishAnotherAttempt(): Boolean {
            val now = System.nanoTime()

            return !isWrite || deadline.timeRemaining(TimeUnit.NANOSECONDS) > now - attemptStart
        }

        private fun afterLostAnswer(nodeId: String, cause: Throwable) {
            lastFailure = cause
            isInDoubt = true

            if (isWrite) {
                preferredNode = nodeAfter(nodeId)
                fail(StoreException.OutcomeUnknown(cause))
            } else {
                retryAfter(nodeId)
            }
        }

        private fun retryAfter(failedNode: String) {
            val nodeId = nodeAfter(failedNode)
            preferredNode = nodeId
            val delay = minOf(TimeUnit.MILLISECONDS.toNanos(RETRY_DELAY_MILLIS), deadline.timeRemaining(TimeUnit.NANOSECONDS))

            try {
                timer.schedule({ attempt(nodeId) }, delay, TimeUnit.NANOSECONDS)
            } catch (closed: RejectedExecutionException) {
                giveUp(closed)
            }
        }

        private fun giveUp(cause: Throwable?) =
            fail(if (isInDoubt && kind == Kind.SPLIT) StoreException.OutcomeUnknown(cause) else StoreException.Unavailable(cause))

        private fun fail(failure: StoreException) = complete { result.completeExceptionally(failure) }

        /** On its own thread, because a callback of the application can wait for another read of the same answer. */
        private fun complete(completion: () -> Unit) {
            Thread.startVirtualThread(completion)
        }
    }

    private fun nodeAfter(nodeId: String): String = nodeIds[(nodeIds.indexOf(nodeId) + 1) % nodeIds.size]
}
