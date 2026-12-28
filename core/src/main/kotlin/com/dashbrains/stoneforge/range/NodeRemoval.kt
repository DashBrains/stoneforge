package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.concurrent.CompletableFuture

private val logger = LoggerFactory.getLogger(NodeRemoval::class.java)

/** Records a removal request and waits for the cluster to finish it. Only the wait belongs to this node. */
internal class NodeRemoval(
    private val ownId: String,
    private val copies: Int,
    private val nodes: () -> NodeList,
    private val ranges: () -> List<RangeHolding>,
    private val leave: (String) -> CompletableFuture<NodeList>,
    private val isStopping: () -> Boolean,
    private val executor: RaftNodeExecutor,
    private val clock: Clock,
) : AutoCloseable {
    private val lock = Any()
    private val callers = mutableSetOf<CompletableFuture<Unit>>()
    private var closed = false

    fun start(nodeId: String, onProgress: (String) -> Unit): CompletableFuture<Unit> {
        if (nodeId.isBlank()) return CompletableFuture.failedFuture(IllegalArgumentException("the node ID cannot be blank"))
        if (nodeId == ownId) {
            return CompletableFuture.failedFuture(IllegalArgumentException("node $ownId cannot remove itself, so ask another node"))
        }
        val state = nodes()[nodeId]?.state
        if (state == NodeState.REMOVED) return CompletableFuture.completedFuture(Unit)

        val waiter = Waiter(nodeId, onProgress)
        val result = waiter.result
        synchronized(lock) {
            if (closed || isStopping()) return CompletableFuture.failedFuture(StoreException.Unavailable())

            callers += result
        }

        result.whenComplete { _, _ -> synchronized(lock) { callers.remove(result) } }
        if (state == NodeState.LEAVING) {
            waiter.driver.dispatch(waiter::poll)
            return result
        }

        leave(nodeId).whenComplete { list, failure ->
            when {
                failure != null -> result.completeExceptionally(failure)
                list[nodeId]?.isRemoved == true -> result.complete(Unit)
                else -> waiter.driver.dispatch(waiter::poll)
            }
        }

        return result
    }

    override fun close() {
        val pending = synchronized(lock) {
            closed = true
            callers.toList()
        }

        for (caller in pending) caller.completeExceptionally(StoreException.Unavailable())
    }

    private inner class Waiter(private val nodeId: String, private val onProgress: (String) -> Unit) {
        val result = CompletableFuture<Unit>()
        val driver = MembersChangeDriver(executor, clock, hasEnded = ::hasEnded, fail = { result.completeExceptionally(it) })
        private var lastMessage: String? = null

        fun poll() {
            if (nodes()[nodeId]?.isRemoved == true) {
                report("removed $nodeId from the list of nodes")
                result.complete(Unit)
                return
            }

            val remaining = ranges().count { !it.isCompleteWithout(nodeId, copies) }
            val message = if (remaining == 0) "waiting for range leaders to confirm that $nodeId has no ranges"
            else "ranges that still have to give up $nodeId or complete their copies: $remaining"
            report(message)
            driver.retry(::poll)
        }

        private fun hasEnded(): Boolean {
            if (isStopping()) result.completeExceptionally(StoreException.Unavailable())

            return result.isDone
        }

        private fun report(message: String) {
            if (result.isDone || message == lastMessage) return

            lastMessage = message
            try {
                onProgress(message)
            } catch (failure: Throwable) {
                logger.warn("a removal progress callback failed on node {}", ownId, failure)
            }
        }
    }
}
