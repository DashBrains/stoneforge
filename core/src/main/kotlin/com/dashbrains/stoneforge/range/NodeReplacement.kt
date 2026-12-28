package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplacementRange
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.storage.NodeList
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

private const val RETRY_MILLIS = 250L
private const val ASK_AGAIN_MILLIS = 1_000L
private const val MAX_NAMED_RANGES = 3

private val logger = LoggerFactory.getLogger(NodeReplacement::class.java)

/**
 * Runs the replacement on the node's upkeep executor. The replica of each range routes its own calls.
 *
 * The dead node leaves the list of nodes last. If this node fails before, the dead one still counts as a node
 * of the cluster, and the same call goes on from there.
 */
internal class NodeReplacement(
    private val nodeId: String,
    private val founders: Set<String>,
    private val nodes: () -> NodeList,
    /** Every range of the cluster, the one with the list of nodes included. */
    private val ranges: () -> List<ReplacementRange>,
    /** Returns what keeps the new node from being added, or `null` if it is ready. */
    private val problemWith: (String) -> CompletableFuture<String?>,
    /** Marks a node as removed. Repeating it is harmless. */
    private val remove: (String) -> CompletableFuture<*>,
    private val isStopping: () -> Boolean,
    private val executor: RaftNodeExecutor,
    private val clock: Clock,
) : AutoCloseable {

    private val lock = Any()
    private var active: Run? = null

    @Volatile
    private var isClosed = false

    fun start(deadNodeId: String, newNodeId: String, onProgress: (String) -> Unit): CompletableFuture<Unit> {
        val caller = Caller(onProgress)
        val run = synchronized(lock) {
            if (isClosed || isStopping()) return CompletableFuture.failedFuture(StoreException.Unavailable())

            active?.let {
                if (!it.matches(deadNodeId, newNodeId)) {
                    return CompletableFuture.failedFuture(IllegalArgumentException("another replacement is already running on node $nodeId"))
                }

                it.callers += caller
                it.dispatch { it.repeatProgress(caller) }
                return caller.result
            }

            val list = nodes()
            val refusal = when {
                newNodeId.isBlank() -> "the new node needs an ID"
                deadNodeId == nodeId -> "node $nodeId cannot replace itself"
                newNodeId == nodeId -> "node $nodeId cannot take the place of another node"
                deadNodeId == newNodeId -> "the dead and new node IDs must differ"
                list[deadNodeId] == null && deadNodeId !in founders -> "node $deadNodeId is unknown to node $nodeId"
                list[newNodeId]?.isRemoved ?: (newNodeId in founders) -> "node $newNodeId was a member before, so the new node needs another ID"
                else -> null
            }
            if (refusal != null) return CompletableFuture.failedFuture(IllegalArgumentException(refusal))

            Run(Replacement(deadNodeId, newNodeId), caller).also { active = it }
        }

        run.dispatch(run::begin)
        return caller.result
    }

    override fun close() {
        val run = synchronized(lock) {
            isClosed = true
            active.also { active = null }
        }

        run?.callers?.forEach { it.result.completeExceptionally(StoreException.Unavailable()) }
    }

    /** Each has its own [result], so that one of them can give up without ending the replacement for the others. */
    private class Caller(val onProgress: (String) -> Unit) {
        val result = CompletableFuture<Unit>()
    }

    private inner class Run(val replacement: Replacement, first: Caller) {
        val callers = CopyOnWriteArrayList(listOf(first))
        private val done = mutableSetOf<Long>()

        /** The voters of the ranges that belong to neither of the two nodes, by the name of the range. */
        private val keptByOthers = linkedMapOf<String, Set<String>>()
        private var lastProgress: String? = null

        fun matches(old: String, new: String): Boolean = replacement.old == old && replacement.new == new

        fun begin() {
            problemWith(replacement.new).whenComplete { problem, failure ->
                dispatch {
                    when {
                        failure != null -> finish(failure)
                        problem != null -> {
                            progress(problem)
                            retry(ASK_AGAIN_MILLIS, ::begin)
                        }
                        else -> next()
                    }
                }
            }
        }

        private fun next() {
            val range = ranges().firstOrNull { it.range.id !in done }

            if (range != null) advance(range) else removeOld()
        }

        /** No range has the old node anymore, also if the new one did not take over all of them. */
        private fun removeOld(): Unit = await("cluster range", operation = { remove(replacement.old) }, repeat = ::removeOld) {
            progress("removed ${replacement.old} from the list of nodes")
            finish(if (keptByOthers.isEmpty()) null else IllegalStateException(describeKept()))
        }

        private fun describeKept(): String {
            val named = keptByOthers.entries.take(MAX_NAMED_RANGES).joinToString { (range, voters) -> "range $range by $voters" }

            return "${replacement.new} did not take over ${keptByOthers.size} of ${done.size} ranges, because ${replacement.old} was already gone from them. " +
                "They are kept by others: $named. If one of these nodes is dead, replace it by ${replacement.new} as well"
        }

        private fun advance(range: ReplacementRange): Unit = await(
            range.description, operation = { range.advance(replacement) }, repeat = { advance(range) },
        ) { step ->
            progress("${range.description}: ${step.description()}")
            if (hasEnded()) return@await

            when (step) {
                ReplacementStep.Done -> catchUp(range)
                is ReplacementStep.NotReplaced -> {
                    keptByOthers[range.range.label] = step.voters
                    catchUp(range)
                }
                is ReplacementStep.Refused -> finish(IllegalArgumentException(step.reason))
                is ReplacementStep.Wait -> retry(RETRY_MILLIS) { advance(range) }
                else -> dispatch { advance(range) }
            }
        }

        private fun catchUp(range: ReplacementRange): Unit = await(
            range.description, operation = range::catchUp, repeat = { catchUp(range) },
        ) {
            // A split committed before Done can still be missing here. Catch up before looking for it.
            // A split committed after Done inherits the finished members.
            done += range.range.id
            next()
        }

        private fun <T> await(
            part: String,
            operation: () -> CompletableFuture<out T>,
            repeat: () -> Unit,
            accept: (T) -> Unit,
        ) {
            if (hasEnded()) return

            operation().whenComplete { answer, failure ->
                dispatch {
                    when (failure) {
                        null -> accept(answer)
                        is StoreException.Unavailable -> {
                            progress("$part: waiting for the range to be available")
                            retry(RETRY_MILLIS, repeat)
                        }
                        is StoreException.OutcomeUnknown -> {
                            progress("$part: waiting to confirm the last step")
                            retry(RETRY_MILLIS, repeat)
                        }
                        else -> finish(failure)
                    }
                }
            }
        }

        private fun retry(pauseMillis: Long, task: () -> Unit) {
            if (hasEnded()) return

            val retryAt = clock.millis() + pauseMillis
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

        private fun hasEnded(): Boolean {
            if (isClosed || isStopping()) finish(StoreException.Unavailable())

            // Under the lock, so that a new caller either finds the run going on or starts another one.
            return synchronized(lock) {
                if (active === this && callers.all { it.result.isDone }) active = null
                active !== this
            }
        }

        private fun finish(failure: Throwable? = null) {
            val cause = synchronized(lock) {
                if (active !== this) return

                active = null
                if (isStopping()) StoreException.Unavailable() else failure
            }

            for (caller in callers) if (cause == null) caller.result.complete(Unit) else caller.result.completeExceptionally(cause)
        }

        private fun progress(message: String) {
            if (message == lastProgress) return

            lastProgress = message
            logger.info("node {} replaces {}: {}", nodeId, replacement.old, message)
            for (caller in callers) tell(caller, message)
        }

        /** The next message can take long, because only changes are reported. */
        fun repeatProgress(caller: Caller) {
            lastProgress?.let { tell(caller, it) }
        }

        private fun tell(caller: Caller, message: String) {
            if (caller.result.isDone) return

            try {
                caller.onProgress(message)
            } catch (failure: Throwable) {
                logger.warn("a replacement progress callback failed on node {}", nodeId, failure)
            }
        }
    }
}

private val ReplacementRange.description: String get() = "range ${range.label}"

private fun ReplacementStep.description(): String = when (this) {
    is ReplacementStep.AddLearner -> "added $nodeId as a learner"
    is ReplacementStep.Remove -> "removed $nodeId"
    is ReplacementStep.Promote -> "promoted $nodeId to voter"
    is ReplacementStep.Wait -> reason
    is ReplacementStep.Refused -> reason
    ReplacementStep.Done -> "replacement is done"
    is ReplacementStep.NotReplaced -> "nothing to replace, it is kept by $voters"
}
