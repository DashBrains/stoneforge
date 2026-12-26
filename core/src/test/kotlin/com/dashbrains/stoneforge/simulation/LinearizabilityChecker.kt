package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import java.util.BitSet
import java.util.TreeMap

/** One client call. [end] is `null` when the client never learned the outcome. */
internal class Call(val request: Request, val start: Long) {
    var end: Long? = null
    var response: Any? = null

    override fun toString() = "[$start..${end ?: "?"}] $request -> ${if (end == null) "?" else response}"
}

internal sealed interface Request {
    data class Get(val key: Bytes) : Request
    data class ReadPage(val scan: Scan) : Request
    data class Apply(val write: Write) : Request
}

/**
 * Checks that a history could have come from one store running one call at a time, where each
 * call takes effect between its start and its end.
 *
 * It is the Wing and Gong search with Lowe's memoization, also used by Knossos and Porcupine.
 * Those tools would add a Clojure or Go toolchain, and this one covers the whole store,
 * including batches and scans, in one model.
 */
internal object LinearizabilityChecker {

    /** Far above what a passing history needs, so reaching it points to a problem worth reading. */
    private const val MAX_STEPS = 500_000

    fun isLinearizable(history: List<Call>): Boolean {
        val calls = history.sortedBy { it.start }
        val completedCount = calls.count { it.end != null }
        val visited = HashSet<Pair<BitSet, Map<Bytes, Bytes>>>()
        val stack = ArrayDeque<Step>()
        stack += Step(BitSet(), emptyMap(), completed = 0)

        while (stack.isNotEmpty()) {
            val step = stack.removeLast()
            if (step.completed == completedCount) return true
            check(visited.size < MAX_STEPS) { "undecided after $MAX_STEPS steps, ${step.completed} of $completedCount calls placed" }

            for (next in nextSteps(calls, step)) {
                if (visited.add(next.done to next.state)) stack += next
            }
        }

        return false
    }

    /**
     * Returns the possible next steps, the most promising one last.
     *
     * A read or a failed conditional write changes nothing wherever it goes, so once it fits it
     * can go first without trying alternatives. That is not true of an applied write: deleting a
     * missing key changes nothing now, but may belong after an overlapping write to that key.
     */
    private fun nextSteps(calls: List<Call>, step: Step): List<Step> {
        val unanswered = mutableListOf<Step>()
        val answered = mutableListOf<Pair<Long, Step>>()

        for (index in candidates(calls, step.done)) {
            val call = calls[index]
            val end = call.end
            val (state, response) = execute(step.state, call.request)
            val changed = state != step.state
            if (end == null && !changed) continue
            if (end != null && response != call.response) continue

            val done = (step.done.clone() as BitSet).apply { set(index) }
            if (end == null) {
                unanswered += Step(done, state, step.completed)
                continue
            }

            val next = Step(done, state, step.completed + 1)
            if (response != WriteResult.Applied) return listOf(next)
            answered += end to next
        }

        return unanswered + answered.sortedByDescending { it.first }.map { it.second }
    }

    private class Step(val done: BitSet, val state: Map<Bytes, Bytes>, val completed: Int)

    /** The calls that can take effect next: those that started before any other remaining call ended. */
    private fun candidates(calls: List<Call>, done: BitSet): List<Int> {
        val remaining = calls.indices.filter { !done[it] }
        val firstEnd = remaining.minOf { calls[it].end ?: Long.MAX_VALUE }

        return remaining.takeWhile { calls[it].start < firstEnd }
    }

    private fun execute(state: Map<Bytes, Bytes>, request: Request): Pair<Map<Bytes, Bytes>, Any?> = when (request) {
        is Request.Get -> state to state[request.key]
        is Request.ReadPage -> state to readPage(state, request.scan)
        is Request.Apply -> apply(state, request.write)
    }

    private fun readPage(state: Map<Bytes, Bytes>, scan: Scan): ScanPage {
        val matching = TreeMap(state).filterKeys { it >= scan.start && (scan.end == null || it < scan.end) }
            .map { (key, value) -> Entry(key, value) }

        return ScanPage(matching.take(scan.limit), matching.getOrNull(scan.limit)?.key)
    }

    private fun apply(state: Map<Bytes, Bytes>, write: Write): Pair<Map<Bytes, Bytes>, WriteResult> {
        val failed = write.conditions.firstOrNull { state[it.key] != it.expectedValue }
        if (failed != null) return state to WriteResult.ConditionFailed(failed.key)

        val changed = state.toMutableMap()
        write.mutations.forEach { mutation ->
            when (mutation) {
                is Mutation.Put -> changed[mutation.key] = mutation.value
                is Mutation.Delete -> changed.remove(mutation.key)
            }
        }

        return changed to WriteResult.Applied
    }
}
