package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MoveTest {
    private val move = Move("from", "to")
    private val end = Bytes.ofUtf8("m")
    private val original = setOf("a", "b", move.from)
    private val expanded = original + move.to

    @Test
    fun `the destination learns and votes before the source leaves`() {
        assertEquals(MembersStep.AddLearner(move.to), step(original))
        assertEquals(MembersStep.Promote(move.to), step(original, learners = setOf(move.to)))
        assertEquals(MembersStep.Remove(move.from), step(expanded))
        assertEquals(MembersStep.Done(end), step(expanded - move.from))
    }

    @Test
    fun `the destination catches up and the larger group can elect a leader before promotion`() {
        val learners = setOf(move.to)
        assertIs<MembersStep.Wait>(step(original, learners, caughtUp = original))
        assertIs<MembersStep.Wait>(step(original, learners, answering = setOf("a", move.from)))
        assertEquals(MembersStep.Promote(move.to), step(original, learners, answering = setOf("a", move.from, move.to)))
    }

    @Test
    fun `the source stays until the destination and a majority of the remaining voters are ready`() {
        assertIs<MembersStep.Wait>(step(expanded, caughtUp = original))
        assertIs<MembersStep.Wait>(step(expanded, answering = original, caughtUp = setOf("a", move.from, move.to)))
        assertIs<MembersStep.Wait>(step(expanded, answering = setOf("a", move.from), caughtUp = expanded))
        assertEquals(MembersStep.Remove(move.from), step(expanded, caughtUp = setOf("a", move.from, move.to)))
    }

    /** Without the source, the range would have a usable copy less than it needs. */
    @Test
    fun `the source stays while another voter does not answer`() {
        assertIs<MembersStep.Wait>(step(expanded, answering = expanded - "b"))
        assertEquals(MembersStep.Remove(move.from), step(expanded))
    }

    @Test
    fun `both voters must answer while moving the only copy`() {
        val voters = setOf(move.from)
        assertEquals(MembersStep.AddLearner(move.to), step(voters, copies = 1))
        assertIs<MembersStep.Wait>(step(voters, setOf(move.to), copies = 1, answering = voters))
        assertEquals(MembersStep.Promote(move.to), step(voters, setOf(move.to), copies = 1))

        val pair = voters + move.to
        assertIs<MembersStep.Wait>(step(pair, copies = 1, answering = voters))
        assertIs<MembersStep.Wait>(step(pair, copies = 1, answering = setOf(move.to)))
        assertEquals(MembersStep.Remove(move.from), step(pair, copies = 1))
        assertEquals(MembersStep.Done(end), step(setOf(move.to), copies = 1))
    }

    @Test
    fun `a node that another change is adding stops a move that has not added its own voter yet`() {
        assertIs<MembersStep.Refused>(step(original, setOf("other")))
        assertIs<MembersStep.Refused>(step(original, setOf("other", move.to)))
        assertEquals(MembersStep.Remove(move.from), step(expanded, setOf("other")))
        assertEquals(MembersStep.Done(end), step(expanded - move.from, setOf("other")))
    }

    @Test
    fun `a learner cannot be moved and unrelated voter configurations are refused`() {
        assertIs<MembersStep.Refused>(step(setOf("a", "b", "other")))
        assertIs<MembersStep.Refused>(step(setOf("a", "b", "other"), setOf(move.to)))
        assertIs<MembersStep.Refused>(step(setOf("a", "b", move.to), setOf(move.from)))
        assertIs<MembersStep.Refused>(step(setOf("a", move.from, move.to)))
        assertIs<MembersStep.Refused>(step(original + "other"))
        assertIs<MembersStep.Refused>(step(original + "other", setOf(move.to)))
        assertIs<MembersStep.Refused>(step(setOf("a", move.from)))
        assertIs<MembersStep.Refused>(step(setOf("a", move.from), setOf(move.to)))
        assertFailsWith<IllegalArgumentException> { Move(move.from, move.from) }
    }

    @Test
    fun `the source stays until it has applied every split`() {
        assertIs<MembersStep.Wait>(step(original + move.to, splitsApplied = original + move.to - move.from))
        assertEquals(MembersStep.Remove(move.from), step(original + move.to, splitsApplied = setOf(move.from)))
    }

    @Test
    fun `every step from a complete range terminates or waits for readiness`() {
        val nodes = setOf("a", "b", "other", move.from, move.to)
        for (copies in listOf(1, 3)) {
            for (voters in subsets(nodes).filter { it.size >= copies }) {
                for (learners in subsets(nodes - voters).filter { it.size <= 2 }) {
                    val members = voters + learners
                    for (answering in subsets(members)) {
                        for (caughtUp in subsets(members)) {
                            walk(LeaderView(members, voters, copies, caughtUp, answering, splitsApplied = emptySet(), end))
                        }
                    }
                }
            }
        }
    }

    private fun walk(initial: LeaderView) {
        val seen = mutableSetOf<LeaderView>()
        var range = initial
        while (seen.add(range)) {
            range = when (val step = move.nextStep(range)) {
                is MembersStep.Done -> {
                    assertEquals(end, step.end)
                    assertTrue(move.from !in range.members && move.to in range.voters, range.toString())
                    return
                }
                is MembersStep.Refused -> return
                is MembersStep.Wait -> {
                    val ready = range.copy(caughtUp = range.members, answering = range.members, splitsApplied = range.members)
                    assertTrue(range != ready, range.toString())
                    ready
                }
                is MembersStep.AddLearner -> {
                    assertEquals(move.to, step.nodeId)
                    assertTrue(move.to !in range.members, range.toString())
                    range.copy(members = range.members + move.to)
                }
                is MembersStep.Promote -> {
                    assertEquals(move.to, step.nodeId)
                    assertTrue(move.to in range.members && move.to !in range.voters && move.to in range.caughtUp, range.toString())
                    assertEquals(range.voterCount, range.voters.size, range.toString())
                    range.copy(voters = range.voters + move.to)
                }
                is MembersStep.Remove -> {
                    assertEquals(move.from, step.nodeId)
                    assertTrue(move.from in range.voters && move.to in range.voters && range.voters.size > range.voterCount, range.toString())
                    range.copy(
                        members = range.members - step.nodeId,
                        voters = range.voters - step.nodeId,
                        caughtUp = range.caughtUp - step.nodeId,
                        answering = range.answering - step.nodeId,
                        splitsApplied = range.splitsApplied - step.nodeId,
                    )
                }
            }
            assertTrue(range.voters.size >= range.voterCount, range.toString())
        }
        error("the move repeated $range from $initial")
    }

    private fun subsets(ids: Set<String>): List<Set<String>> =
        ids.fold(listOf(emptySet())) { groups, id -> groups + groups.map { it + id } }

    private fun step(
        voters: Set<String>,
        learners: Set<String> = emptySet(),
        copies: Int = 3,
        caughtUp: Set<String> = voters + learners,
        answering: Set<String> = voters + learners,
        splitsApplied: Set<String> = voters + learners,
    ): MembersStep = move.nextStep(LeaderView(voters + learners, voters, copies, caughtUp, answering, splitsApplied, end))
}
