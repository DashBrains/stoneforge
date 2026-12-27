package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.storage.GroupMembers
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ReplacementTest {

    private val address = InetSocketAddress.createUnresolved("n4.example", 7_000)
    private val replacement = Replacement("n3", "n4", address)

    private fun nextStep(
        voting: String,
        learners: String = "",
        first: String = "n1 n2 n3",
        caughtUp: String = "n1 n2 n4",
        answering: String = "n1 n2 n4",
        voterCount: Int = 3,
        newAddress: InetSocketAddress? = address,
    ): ReplacementStep {
        val addresses = (ids(voting) + ids(learners)).associateWith { if (it == "n4") newAddress else null }
        val members = GroupMembers(addresses, voting = ids(voting))

        return replacement.nextStep(LeaderView(members, GroupMembers(ids(first), ids(first)), voterCount, ids(caughtUp), ids(answering)))
    }

    private fun ids(text: String): Set<String> = text.split(" ").filter { it.isNotEmpty() }.toSet()

    @Test
    fun `the new node learns, the old one leaves, the new one votes`() {
        assertEquals(ReplacementStep.AddLearner("n4", address), nextStep("n1 n2 n3"))
        assertEquals(ReplacementStep.Remove("n3"), nextStep("n1 n2 n3", "n4"))
        assertEquals(ReplacementStep.Promote("n4"), nextStep("n1 n2", "n4"))
        assertEquals(ReplacementStep.Done, nextStep("n1 n2 n4"))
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
        assertEquals(ReplacementStep.AddLearner("n4", address), nextStep("n1 n2", first = "n1 n2"))
    }

    /** The other node can be dead as well, so the caller has to know that the new node did not come here. */
    @Test
    fun `a range that an earlier replacement gave to another node does not count as done`() {
        assertEquals(ReplacementStep.NotReplaced(setOf("n1", "n2", "n9")), nextStep("n1 n2 n9"))
        assertEquals(ReplacementStep.NotReplaced(setOf("n1", "n2", "n9")), nextStep("n1 n2 n9", "n4"))
    }

    @Test
    fun `a learner with a wrong address leaves and comes back with the right one`() {
        val wrong = InetSocketAddress.createUnresolved("n4.example", 7_001)

        assertEquals(ReplacementStep.Remove("n4"), nextStep("n1 n2 n3", "n4", newAddress = wrong))
        assertEquals(ReplacementStep.Remove("n4"), nextStep("n1 n2", "n4", newAddress = wrong))
        assertIs<ReplacementStep.Refused>(nextStep("n1 n2 n4", newAddress = wrong))
        assertEquals(ReplacementStep.Remove("n3"), nextStep("n1 n2 n3", "n4", newAddress = null), "an unknown address is not a wrong one")
    }

    @Test
    fun `two voters cannot replace each other`() {
        assertIs<ReplacementStep.Refused>(nextStep("n1 n3 n4"))
        assertFailsWith<IllegalArgumentException> { Replacement("n3", "n3", address) }
    }

    /** It voted once and may have lost the memory of that with its disk. MicroRaft refuses such a node for the same reason. */
    @Test
    fun `a node that kept the range before cannot join it as a new one`() {
        assertIs<ReplacementStep.Refused>(nextStep("n1 n2 n3", first = "n1 n2 n4"))
        assertEquals(ReplacementStep.Promote("n4"), nextStep("n1 n2", "n4", first = "n1 n2 n4"))
    }
}
