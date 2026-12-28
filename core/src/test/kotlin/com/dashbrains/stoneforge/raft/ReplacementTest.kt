package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

private val END = Bytes.ofUtf8("m")

class ReplacementTest {

    private val replacement = Replacement("n3", "n4")

    private fun nextStep(
        voting: String,
        learners: String = "",
        caughtUp: String = "n1 n2 n4",
        answering: String = "n1 n2 n4",
        voterCount: Int = 3,
        plan: MembersPlan = replacement,
    ): MembersStep {
        val voters = ids(voting)

        return plan.nextStep(LeaderView(voters + ids(learners), voters, voterCount, ids(caughtUp), ids(answering), splitsApplied = emptySet(), END))
    }

    private fun ids(text: String): Set<String> = text.split(" ").filter { it.isNotEmpty() }.toSet()

    @Test
    fun `the new node learns, the old one leaves, the new one votes`() {
        assertEquals(MembersStep.AddLearner("n4"), nextStep("n1 n2 n3"))
        assertEquals(MembersStep.Remove("n3"), nextStep("n1 n2 n3", "n4"))
        assertEquals(MembersStep.Promote("n4"), nextStep("n1 n2", "n4"))
        assertEquals(MembersStep.Done(END), nextStep("n1 n2 n4"))
    }

    @Test
    fun `nothing leaves and nobody votes before the new node has the data`() {
        assertIs<MembersStep.Wait>(nextStep("n1 n2 n3", "n4", caughtUp = "n1 n2"))
        assertIs<MembersStep.Wait>(nextStep("n1 n2", "n4", caughtUp = "n1 n2"))
    }

    @Test
    fun `the old node stays while too few of the other voters answer`() {
        assertIs<MembersStep.Wait>(nextStep("n1 n2 n3", "n4", answering = "n1 n4"))
        assertIs<MembersStep.Wait>(nextStep("n1 n2 n3 n5 n6", "n4", answering = "n1 n2 n4", voterCount = 5))
        assertEquals(MembersStep.Remove("n3"), nextStep("n1 n2 n3 n5 n6", "n4", answering = "n1 n2 n5", voterCount = 5))
    }

    @Test
    fun `a learner that an earlier attempt left behind goes first`() {
        assertEquals(MembersStep.Remove("n5"), nextStep("n1 n2 n3", "n5"))
        assertEquals(MembersStep.Remove("n3"), nextStep("n1 n2", "n3"))
    }

    @Test
    fun `a range that was split while a voter was missing gets the new node`() {
        assertEquals(MembersStep.AddLearner("n4"), nextStep("n1 n2"))
    }

    @Test
    fun `a range with a voter too few gets one without an old node`() {
        val steps = listOf("n1 n2" to "", "n1 n2" to "n4", "n1 n2 n4" to "", "n1 n2 n3" to "").map { (voters, learners) -> nextStep(voters, learners, plan = Replacement(null, "n4")) }

        assertEquals(listOf(MembersStep.AddLearner("n4"), MembersStep.Promote("n4"), MembersStep.Done(END), MembersStep.Done(END)), steps)
    }

    /** With more nodes than copies, most ranges never had the old node. */
    @Test
    fun `a complete range without the old node needs nothing`() {
        assertEquals(MembersStep.Done(END), nextStep("n1 n2 n9"))
        assertEquals(MembersStep.Done(END), nextStep("n1 n2 n9", "n5"), "another learner is not in the way")
        assertEquals(MembersStep.Done(END), nextStep("n1 n2 n9", "n4"), "a move can be bringing the new node here")
    }

    @Test
    fun `the old node also leaves a range in which it only learns`() {
        assertEquals(MembersStep.Remove("n3"), nextStep("n1 n2 n9", "n3"))
    }

    /** The split came after the old node had left, so the first members of the new range are too few. */
    @Test
    fun `a range that began with too few voters is not complete`() {
        assertEquals(MembersStep.Promote("n4"), nextStep("n1 n2", "n4"))
    }

    /** A move added a voter and did not get to remove the other one before a node was lost. */
    @Test
    fun `a range with a voter too many loses the old node and gets no new one`() {
        assertEquals(MembersStep.Remove("n3"), nextStep("n1 n2 n3 n5"))
        assertEquals(MembersStep.Remove("n4"), nextStep("n1 n2 n3 n5", "n4"))
        assertEquals(MembersStep.Remove("n3"), nextStep("n1 n2 n3 n4"), "the new node votes already")
        assertIs<MembersStep.Wait>(nextStep("n1 n2 n3 n5", answering = "n1"))
        assertEquals(MembersStep.Done(END), nextStep("n1 n2 n5"))
    }

    @Test
    fun `two voters cannot replace each other`() {
        assertIs<MembersStep.Refused>(nextStep("n1 n3 n4"))
        assertFailsWith<IllegalArgumentException> { Replacement("n3", "n3") }
    }
}
