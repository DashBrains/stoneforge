package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import java.net.InetSocketAddress
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class NewNodeCheckTest {

    /** Someone can remove it after the replacement started. Asking again would never end. */
    @Test
    fun `a new node that was removed fails the check for good`() {
        val removed = ClusterNode("n4", InetSocketAddress.createUnresolved("localhost", 7400), instanceId = 4, state = NodeState.REMOVED)
        val check = NewNodeCheck(
            NodeIdentity("n1", setOf("n1"), emptyList(), instanceId = 1),
            nodes = { NodeList(5, mapOf("n4" to removed)) },
            addressOf = { null },
        )

        val failure = assertFailsWith<ExecutionException> { check.problemWith("n4").get(10, TimeUnit.SECONDS) }.cause

        assertContains(assertIs<IllegalArgumentException>(failure).message.orEmpty(), "n4 was removed")
    }

    @Test
    fun `a node that is leaving fails before its address is looked up`() {
        val leaving = ClusterNode("n4", null, instanceId = 4, state = NodeState.LEAVING)
        val check = NewNodeCheck(
            NodeIdentity("n1", setOf("n1"), emptyList(), instanceId = 1),
            nodes = { NodeList(5, mapOf("n4" to leaving)) },
            addressOf = { error("a leaving node cannot be a target") },
        )

        val failure = assertFailsWith<ExecutionException> { check.problemWith("n4").get(10, TimeUnit.SECONDS) }.cause

        assertContains(assertIs<IllegalArgumentException>(failure).message.orEmpty(), "n4 is leaving")
    }
}
