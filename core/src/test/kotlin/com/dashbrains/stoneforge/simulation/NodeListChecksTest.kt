package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith

class NodeListChecksTest {
    @Test
    fun `a committed list cannot put a leaving node back in service`() {
        val identity = NodeIdentity("watcher", setOf("watcher"), emptyList(), instanceId = 2)
        val leaving = NodeList(4, mapOf("old" to ClusterNode("old", null, 1, NodeState.LEAVING)))
        val active = NodeList(5, mapOf("old" to ClusterNode("old", null, 1, NodeState.ACTIVE)))
        val checker = NodeListChecks()
        checker.onStart(identity, leaving)

        val failure = assertFailsWith<AssertionError> { checker.onLearned(identity, active, active) }

        assertContains(failure.message.orEmpty(), "old became active in version 5 after leaving in version 4")
    }
}
