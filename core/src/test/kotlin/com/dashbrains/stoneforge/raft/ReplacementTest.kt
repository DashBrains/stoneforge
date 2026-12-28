package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.GroupMembers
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
        first: String = "n1 n2 n3",
        caughtUp: String = "n1 n2 n4",
        answering: String = "n1 n2 n4",
        voterCount: Int = 3,
    ): ReplacementStep {
        val members = GroupMembers(ids(voting) + ids(learners), voting = ids(voting))

        return replacement.nextStep(LeaderView(members, GroupMembers(ids(first), ids(first)), voterCount, ids(caughtUp), ids(answering), END))
    }

    private fun ids(text: String): Set<String> = text.split(" ").filter { it.isNotEmpty() }.toSet()

    @Test
    fun `the new node learns, the old one leaves, the new one votes`() {
        assertEquals(ReplacementStep.AddLearner("n4"), nextStep("n1 n2 n3"))
        assertEquals(ReplacementStep.Remove("n3"), nextStep("n1 n2 n3", "n4"))
        assertEquals(ReplacementStep.Promote("n4"), nextStep("n1 n2", "n4"))
        assertEquals(ReplacementStep.Done(END), nextStep("n1 n2 n4"))
    }

    @Test
    fun `nothing leaves and nobody votes before the new node has the data`() {
        assertIs<ReplacementStep.Wait>(nextStep("n1 n2 n3", "n4", caughtUp = "n1 n2"))
        assertIs<ReplacementStep.Wait>(nextStep("n1 n2", "n4", caughtUp = "n1 n2"))
    }

    @Test
    fun `the old node stays while too few of the other voters answer`() {
        assertIs<ReplacementStep.Wait>(nextStep("n1 n2 n3", "n4", answering = "n1 n4"))
        assertIs<ReplacementStep.Wait>(nextStep("n1 n2 n3 n5 n6", "n4", answering = "n1 n2 n4", voterCount = 5))
        assertEquals(ReplacementStep.Remove("n3"), nextStep("n1 n2 n3 n5 n6", "n4", answering = "n1 n2 n5", voterCount = 5))
    }

    @Test
    fun `a learner that an earlier attempt left behind goes first`() {
        assertEquals(ReplacementStep.Remove("n5"), nextStep("n1 n2 n3", "n5"))
        assertEquals(ReplacementStep.Remove("n3"), nextStep("n1 n2", "n3"))
    }

    @Test
    fun `a range that was split while a voter was missing gets the new node`() {
        assertEquals(ReplacementStep.AddLearner("n4"), nextStep("n1 n2", first = "n1 n2"))
    }

    /** With more nodes than copies, most ranges never had the old node. */
    @Test
    fun `a complete range without the old node needs nothing`() {
        assertEquals(ReplacementStep.Done(END), nextStep("n1 n2 n9"))
        assertEquals(ReplacementStep.Done(END), nextStep("n1 n2 n9", "n5"), "another learner is not in the way")
    }

    @Test
    fun `the old node also leaves a range in which it only learns`() {
        assertEquals(ReplacementStep.Remove("n3"), nextStep("n1 n2 n9", "n3"))
    }

    /** The split came after the old node had left, so the first members of the new range are too few. */
    @Test
    fun `a range that began with too few voters is not complete`() {
        assertEquals(ReplacementStep.Promote("n4"), nextStep("n1 n2", "n4", first = "n1 n2"))
    }

    @Test
    fun `two voters cannot replace each other`() {
        assertIs<ReplacementStep.Refused>(nextStep("n1 n3 n4"))
        assertFailsWith<IllegalArgumentException> { Replacement("n3", "n3") }
    }

    /** It voted once and may have lost the memory of that with its disk. MicroRaft refuses such a node for the same reason. */
    @Test
    fun `a node that kept the range before cannot join it as a new one`() {
        assertIs<ReplacementStep.Refused>(nextStep("n1 n2 n3", first = "n1 n2 n4"))
        assertEquals(ReplacementStep.Promote("n4"), nextStep("n1 n2", "n4", first = "n1 n2 n4"))
    }
}
