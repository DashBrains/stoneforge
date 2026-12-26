package com.dashbrains.stoneforge.history

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import java.util.BitSet

/**
 * Checks that a history could have come from one store running one call at a time, where each
 * call takes effect between its start and its end.
 *
 * It is the Wing and Gong search with Lowe's memoization, also used by Knossos and Porcupine.
 * Those tools would add a Clojure or Go toolchain, and this one covers the whole store,
 * including batches, scans, ranges and splits, in one model. A store starts with the [splitKeys].
 */
class LinearizabilityChecker(private val splitKeys: List<Bytes> = emptyList()) {

    fun isLinearizable(history: List<Call>): Boolean {
        val calls = withoutUnseenValues(history.sortedBy { it.start })
        val completedCount = calls.count { it.end != null }
        val visited = VisitedSteps(calls)
        val stack = ArrayDeque<Step>()
        stack += Step(BitSet(), StoreModel(splitKeys = splitKeys.toSet()), completed = 0)

        while (stack.isNotEmpty()) {
            val step = stack.removeLast()
            if (step.completed == completedCount) return true
            check(visited.count < MAX_STEPS) {
                "undecided after $MAX_STEPS steps, ${step.completed} of $completedCount calls placed:\n${calls.joinToString("\n")}"
            }

            for (next in nextSteps(calls, step)) {
                if (visited.add(next)) stack += next
            }
        }

        return false
    }

    /**
     * Replaces every written value that no answer and no condition mentions with the same value.
     * Nothing in the history can tell them apart, and the search then has far fewer states to try.
     */
    private fun withoutUnseenValues(calls: List<Call>): List<Call> {
        val seen = calls.flatMap(::mentionedValues).toSet()
        val unseen = generateSequence(0) { it + 1 }.map { Bytes.ofUtf8("unseen$it") }.first { it !in seen }

        return calls.map { call ->
            val write = (call.request as? Request.Apply)?.write ?: return@map call
            val mutations = write.mutations.map { if (it is Mutation.Put && it.value !in seen) Mutation.Put(it.key, unseen) else it }

            Call(Request.Apply(Write(mutations, write.conditions)), call.start).also {
                it.end = call.end
                it.response = call.response
            }
        }
    }

    private fun mentionedValues(call: Call): List<Bytes> = when (val request = call.request) {
        is Request.Get -> listOfNotNull(call.response as Bytes?)
        is Request.ReadPage -> (call.response as ScanPage?)?.entries.orEmpty().map { it.value }
        is Request.Apply -> request.write.conditions.mapNotNull { it.expectedValue }
        is Request.Split -> emptyList()
    }

    /**
     * Returns the possible next steps, the most promising one last.
     *
     * A read or a failed conditional write changes nothing wherever it goes, so once it fits it
     * can go first without trying alternatives. The same goes for a split where a range starts
     * already, because no range ever goes away. That is not true of an applied write: deleting a
     * missing key changes nothing now, but may belong after an overlapping write to that key.
     */
    private fun nextSteps(calls: List<Call>, step: Step): List<Step> {
        val unanswered = mutableListOf<Step>()
        val answered = mutableListOf<Pair<Long, Step>>()
        val unansweredRequests = mutableSetOf<Request>()

        for (index in candidates(calls, step.done)) {
            val call = calls[index]
            val end = call.end
            // Two equal writes without an answer can replace each other, so trying one is enough.
            if (end == null && !unansweredRequests.add(call.request)) continue

            val (state, response) = execute(step.state, call)
            val changed = state != step.state
            if (end == null && !changed) continue
            if (end != null && response != call.response) continue

            val done = (step.done.clone() as BitSet).apply { set(index) }
            if (end == null) {
                unanswered += Step(done, state, step.completed)
                continue
            }

            val next = Step(done, state, step.completed + 1)
            if (response != WriteResult.Applied || call.request is Request.Split && !changed) return listOf(next)
            answered += end to next
        }

        return unanswered + answered.sortedByDescending { it.first }.map { it.second }
    }

    private class Step(val done: BitSet, val state: StoreModel, val completed: Int)

    /**
     * Remembers the steps already tried. A step is useless if an earlier one has the same data and
     * the same answered calls, and used no unanswered write that this one did not use. The earlier
     * one can still place every write that this one can. Without this rule, each unanswered write
     * would double the number of steps.
     */
    private class VisitedSteps(calls: List<Call>) {
        private val unanswered = BitSet().apply { calls.forEachIndexed { index, call -> set(index, call.end == null) } }
        private val usedWrites = HashMap<Pair<BitSet, StoreModel>, MutableList<BitSet>>()

        var count = 0
            private set

        /** Returns whether the step is worth trying. */
        fun add(step: Step): Boolean {
            val answered = (step.done.clone() as BitSet).apply { andNot(unanswered) }
            val used = (step.done.clone() as BitSet).apply { and(unanswered) }
            val earlier = usedWrites.getOrPut(answered to step.state) { mutableListOf() }
            if (earlier.any { it.isSubsetOf(used) }) return false

            earlier += used
            count++

            return true
        }

        private fun BitSet.isSubsetOf(other: BitSet) = (clone() as BitSet).apply { andNot(other) }.isEmpty
    }

    /** The calls that can take effect next: those that started before any other remaining call ended. */
    private fun candidates(calls: List<Call>, done: BitSet): List<Int> {
        val candidates = mutableListOf<Int>()
        var firstEnd = Long.MAX_VALUE
        var index = done.nextClearBit(0)

        // The calls are sorted by their start, so every later one also starts after the first end.
        while (index < calls.size && calls[index].start < firstEnd) {
            candidates += index
            firstEnd = minOf(firstEnd, calls[index].end ?: Long.MAX_VALUE)
            index = done.nextClearBit(index + 1)
        }

        return candidates
    }

    /** Returns the store after the [call] and an answer to it, which is the one it got if that is possible. */
    private fun execute(state: StoreModel, call: Call): Pair<StoreModel, Any?> = when (val request = call.request) {
        is Request.Get -> state to state.entries[request.key]
        is Request.ReadPage -> state to state.page(request.scan)
        is Request.Split -> state.split(request.key) to WriteResult.Applied
        is Request.Apply -> {
            val refusals = state.refusals(request.write)
            if (refusals.isEmpty()) state.apply(request.write) else state to (refusals.find { it == call.response } ?: refusals.first())
        }
    }

    private companion object {
        /** Far above what a passing history needs, so reaching it points to a problem worth reading. */
        const val MAX_STEPS = 500_000
    }
}
