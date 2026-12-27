package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplacementRange
import com.dashbrains.stoneforge.raft.ReplacementStep
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

private const val RETRY_MILLIS = 250L
private val logger = LoggerFactory.getLogger(NodeReplacement::class.java)

/** Runs the replacement on the node's upkeep executor. The replica of each range routes its own calls. */
internal class NodeReplacement(
    private val nodeId: String,
    private val founders: Set<String>,
    /** Those whose messages this node accepts. */
    private val members: () -> Set<String>,
    private val hasMet: (String) -> Boolean,
    private val ranges: () -> List<ReplacementRange>,
    private val isStopping: () -> Boolean,
    private val executor: RaftNodeExecutor,
    private val clock: Clock,
) : AutoCloseable {

    private val lock = Any()
    private var active: Run? = null

    @Volatile
    private var isClosed = false

    fun start(deadNodeId: String, newNodeId: String, newAddress: InetSocketAddress, onProgress: (String) -> Unit): CompletableFuture<Unit> {
        val address = InetSocketAddress.createUnresolved(newAddress.hostString, newAddress.port)
        val run = synchronized(lock) {
            if (isClosed || isStopping()) return CompletableFuture.failedFuture(StoreException.Unavailable())

            active?.let {
                if (!it.matches(deadNodeId, newNodeId, address)) {
                    return CompletableFuture.failedFuture(IllegalArgumentException("another replacement is already running on node $nodeId"))
                }
                if (it.result.isDone) {
                    return CompletableFuture.failedFuture(IllegalArgumentException("the previous replacement is still stopping on node $nodeId"))
                }

                it.listeners += onProgress
                return it.result
            }

            val current = members()
            val refusal = when {
                deadNodeId == nodeId -> "node $nodeId cannot replace itself"
                newNodeId == nodeId -> "node $nodeId cannot take the place of another node"
                deadNodeId == newNodeId -> "the dead and new node IDs must differ"
                deadNodeId !in current && deadNodeId !in founders && !hasMet(deadNodeId) -> "node $deadNodeId is unknown to node $nodeId"
                newNodeId !in current && (newNodeId in founders || hasMet(newNodeId)) -> "node $newNodeId was a member before, so the new node needs another ID"
                else -> null
            }
            if (refusal != null) return CompletableFuture.failedFuture(IllegalArgumentException(refusal))

            Run(Replacement(deadNodeId, newNodeId, address), onProgress).also { active = it }
        }

        run.dispatch(run::next)
        return run.result
    }

    override fun close() {
        val run = synchronized(lock) {
            isClosed = true
            active.also { active = null }
        }

        run?.result?.completeExceptionally(StoreException.Unavailable())
    }

    private inner class Run(val replacement: Replacement, listener: (String) -> Unit) {
        val result = CompletableFuture<Unit>()
        val listeners = CopyOnWriteArrayList(listOf(listener))
        private val done = mutableSetOf<Long>()
        private var lastProgress: String? = null

        fun matches(old: String, new: String, address: InetSocketAddress): Boolean =
            replacement.old == old && replacement.new == new && replacement.address == address

        fun next() {
            val range = ranges().firstOrNull { it.range.id !in done } ?: return finish()
            advance(range)
        }

        private fun advance(range: ReplacementRange): Unit = await(
            range, operation = { range.advance(replacement) }, repeat = { advance(range) },
        ) { step ->
            progress(range, step.description())
            if (hasEnded()) return@await

            when (step) {
                ReplacementStep.Done -> catchUp(range)
                is ReplacementStep.Refused -> finish(IllegalArgumentException(step.reason))
                is ReplacementStep.Wait -> retry { advance(range) }
                else -> dispatch { advance(range) }
            }
        }

        private fun catchUp(range: ReplacementRange): Unit = await(
            range, operation = range::catchUp, repeat = { catchUp(range) },
        ) {
            // A split committed before Done can still be missing here. Catch up before looking for it.
            // A split committed after Done inherits the finished members.
            done += range.range.id
            next()
        }

        private fun <T> await(
            range: ReplacementRange,
            operation: () -> CompletableFuture<T>,
            repeat: () -> Unit,
            accept: (T) -> Unit,
        ) {
            if (hasEnded()) return

            operation().whenComplete { answer, failure ->
                dispatch {
                    when (failure) {
                        null -> accept(answer)
                        is StoreException.Unavailable -> {
                            progress(range, "waiting for the range to be available")
                            retry(repeat)
                        }
                        is StoreException.OutcomeUnknown -> {
                            progress(range, "waiting to confirm the last step")
                            retry(repeat)
                        }
                        else -> finish(failure)
                    }
                }
            }
        }

        private fun retry(task: () -> Unit) {
            if (hasEnded()) return

            val retryAt = clock.millis() + RETRY_MILLIS
            waitUntil(retryAt, task)
        }

        private fun waitUntil(retryAt: Long, task: () -> Unit) {
            val remaining = retryAt - clock.millis()
            if (remaining <= 0) return task()

            executor.schedule({ if (!hasEnded()) waitUntil(retryAt, task) }, remaining, TimeUnit.MILLISECONDS)
        }

        fun dispatch(task: () -> Unit) {
            try {
                executor.execute { if (!hasEnded()) task() }
            } catch (stopped: RejectedExecutionException) {
                finish(StoreException.Unavailable(stopped))
            }
        }

        private fun hasEnded(): Boolean = when {
            isClosed || isStopping() -> {
                finish(StoreException.Unavailable())
                true
            }
            result.isDone -> {
                finish()
                true
            }
            else -> false
        }

        private fun finish(failure: Throwable? = null) {
            val cause = synchronized(lock) {
                if (active !== this) return

                active = null
                if (isStopping()) StoreException.Unavailable() else failure
            }

            if (cause == null) result.complete(Unit) else result.completeExceptionally(cause)
        }

        private fun progress(range: ReplacementRange, description: String) {
            val message = "range ${range.range.label}: $description"
            if (message == lastProgress) return

            lastProgress = message
            logger.info("node {} {}", nodeId, message)
            for (listener in listeners) {
                try {
                    listener(message)
                } catch (failure: Throwable) {
                    logger.warn("a replacement progress callback failed on node {}", nodeId, failure)
                }
            }
        }
    }
}

private fun ReplacementStep.description(): String = when (this) {
    is ReplacementStep.AddLearner -> "added $nodeId as a learner"
    is ReplacementStep.Remove -> "removed $nodeId"
    is ReplacementStep.Promote -> "promoted $nodeId to voter"
    is ReplacementStep.Wait -> reason
    is ReplacementStep.Refused -> reason
    ReplacementStep.Done -> "replacement is done"
}
