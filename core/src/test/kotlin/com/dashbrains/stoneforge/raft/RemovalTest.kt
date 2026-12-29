package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

private val END = Bytes.ofUtf8("m")

class RemovalTest {
    private val voters = setOf("n1", "n2", "n3", "n4")

    @Test
    fun `a learner and a voter that the range does not need go away`() {
        assertEquals(MembersStep.Remove("n5"), nextStep("n5", setOf("n1", "n2", "n3"), learners = setOf("n5")))
        assertEquals(MembersStep.Remove("n4"), nextStep("n4", voters))
        assertEquals(MembersStep.Done(END), nextStep("n4", voters - "n4"))
    }

    @Test
    fun `a range never gives up a copy that it needs`() {
        for (isLost in listOf(false, true)) assertIs<MembersStep.Refused>(nextStep("n3", setOf("n1", "n2", "n3"), isLost = isLost))
        assertIs<MembersStep.Refused>(nextStep("n1", setOf("n1"), copies = 1))
    }

    @Test
    fun `most of the others must have the data and answer`() {
        for (isLost in listOf(false, true)) {
            assertIs<MembersStep.Wait>(nextStep("n4", voters, isLost = isLost, answering = setOf("n1", "n4")))
            assertIs<MembersStep.Wait>(nextStep("n4", voters, isLost = isLost, caughtUp = setOf("n1", "n4")))
        }
    }

    @Test
    fun `a healthy voter stays while another one does not answer`() {
        assertIs<MembersStep.Wait>(nextStep("n4", voters, answering = voters - "n3"))
        assertEquals(MembersStep.Remove("n4"), nextStep("n4", voters, isLost = true, answering = voters - "n3"))
    }

    @Test
    fun `only a lost node leaves before it has applied every split`() {
        assertIs<MembersStep.Wait>(nextStep("n4", voters, splitsApplied = voters - "n4"))
        assertEquals(MembersStep.Remove("n4"), nextStep("n4", voters, isLost = true, splitsApplied = voters - "n4"))
    }

    private fun nextStep(
        node: String,
        voters: Set<String>,
        learners: Set<String> = emptySet(),
        isLost: Boolean = false,
        copies: Int = 3,
        caughtUp: Set<String> = voters,
        answering: Set<String> = voters,
        splitsApplied: Set<String> = voters,
    ): MembersStep = Removal(node, isLost).nextStep(LeaderView(voters + learners, voters, copies, caughtUp, answering, splitsApplied, END))
}
