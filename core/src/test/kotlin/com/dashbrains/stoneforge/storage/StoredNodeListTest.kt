package com.dashbrains.stoneforge.storage

import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StoredNodeListTest {

    @TempDir
    lateinit var directory: Path

    private val identity = NodeIdentity("n1", setOf("n1", "n2"), emptyList(), instanceId = 1)
    private val own = ClusterNode("n1", InetSocketAddress.createUnresolved("::1", 7_000), 1)
    private val other = ClusterNode("n2", address = null, instanceId = 2)

    /** Whoever hears of the list can act on it at once. */
    @Test
    fun `a list is on the disk before anyone can see it`() {
        val original = directory.resolve("original")
        val copy = directory.resolve("copy")
        val list = listOf(5, own, other.copy(state = NodeState.REMOVED))
        NodeDatabase.open(original).use { database ->
            StoredNodeList(database, identity).use { nodes ->
                nodes.onChange = {
                    assertEquals(list, nodes.current)
                    database.copyAfterPowerLoss(original, copy)
                }
                nodes.offer(list)
            }
        }

        NodeDatabase.open(copy).use { assertEquals(list, StoredNodeList(it, identity).current) }
    }

    @Test
    fun `an older list changes nothing`() = withNodes { nodes ->
        nodes.offer(listOf(5, own, other))
        nodes.onChange = { error("nothing is new") }

        nodes.offer(listOf(4, own))
        nodes.offer(listOf(5, own, other))

        assertEquals(listOf(5, own, other), nodes.current)
    }

    /** The version counts even if the nodes are the same. Otherwise a later list could look older than one that others have. */
    @Test
    fun `a newer list with the same nodes counts as well`() = withNodes { nodes ->
        nodes.offer(listOf(5, own))
        nodes.offer(listOf(7, own))
        nodes.offer(listOf(6, own))

        assertEquals(7, nodes.current.version)
    }

    @Test
    fun `a list that takes back what is known comes from another cluster`() = withNodes { nodes ->
        val known = listOf(5, own, other.copy(state = NodeState.REMOVED))
        nodes.offer(known)

        for (foreign in listOf(listOf(9, own), listOf(9, own, other), listOf(9, own.copy(instanceId = 8), other.copy(state = NodeState.REMOVED)))) nodes.offer(foreign)

        assertEquals(known, nodes.current)
        assertNull(nodes.exclusion)
    }

    @Test
    fun `a newer list cannot turn a leaving node active again`() = withNodes { nodes ->
        val leaving = listOf(5, own.copy(state = NodeState.LEAVING), other)
        nodes.offer(leaving)
        assertNull(nodes.exclusion)

        nodes.offer(listOf(6, own, other))

        assertEquals(leaving, nodes.current)
        val removed = listOf(7, own.copy(state = NodeState.REMOVED), other)
        nodes.offer(removed)
        assertEquals(removed, nodes.current)
    }

    @Test
    fun `the list excludes a node that was removed or has another data directory`() {
        withNodes { nodes ->
            nodes.offer(listOf(3, other))
            assertNull(nodes.exclusion, "the node is not registered yet")
            nodes.offer(listOf(5, own, other))
            assertNull(nodes.exclusion)
            nodes.offer(listOf(6, own.copy(state = NodeState.REMOVED), other))
            assertContains(checkNotNull(nodes.exclusion), "was removed from the cluster")
        }
        withNodes { nodes ->
            nodes.offer(listOf(5, own.copy(instanceId = 3)))
            assertContains(checkNotNull(nodes.exclusion), "has lost its data")
        }
    }

    private fun listOf(version: Long, vararg nodes: ClusterNode) = NodeList(version, nodes.associateBy(ClusterNode::id))

    private var databaseCount = 0

    private fun withNodes(test: (StoredNodeList) -> Unit) =
        NodeDatabase.open(directory.resolve("${databaseCount++}")).use { database -> StoredNodeList(database, identity).use(test) }
}
