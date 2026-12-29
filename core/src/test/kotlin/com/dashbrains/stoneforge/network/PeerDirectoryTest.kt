package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KnownPeers
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import com.dashbrains.stoneforge.storage.StoredNodeList
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PeerDirectoryTest {

    @TempDir
    lateinit var path: Path

    private val founderAddresses = mapOf("n1" to address(7100), "n2" to address(7200), "n3" to address(7300))
    private val identity = NodeIdentity("n1", founderAddresses.keys, emptyList(), instanceId = 1, founderAddresses)
    private val database by lazy { NodeDatabase.open(path.resolve("member")) }
    private val nodes by lazy { StoredNodeList(database, identity) }
    private val knownPeers by lazy { KnownPeers(database) }

    @AfterTest
    fun close() = database.close()

    @Test
    fun `resolves settings before the list and the list before the first addresses of the founders`() {
        val directory = directory(settings = mapOf("n1" to address(8100)))
        nodes.offer(NodeList(5, listOf(node("n1", 1, 9100), node("n2", 2, 9200), node("later", 4, 9400)).associateBy { it.id }))

        assertEquals(mapOf("n2" to address(9200), "n3" to address(7300), "later" to address(9400)), directory.reachableNodes())
        assertEquals(mapOf("n1" to address(8100), "n2" to address(9200), "n3" to address(7300)), directory.founderAddresses())
        assertNull(directory.reachableAddress("unknown"))
    }

    /** Otherwise the founders could not elect the leader through which they register. */
    @Test
    fun `founders accept each other before anyone is registered`() {
        val directory = directory()

        assertEquals(setOf("n1", "n2", "n3"), directory.members())
        assertEquals(Refusal.NONE, directory.admit("n2", 2))
        assertEquals(Refusal.UNKNOWN, directory.admit("later", 4))
        assertNull(knownPeers["later"])
    }

    @Test
    fun `a founder that lost its data before it was registered is refused, also after a restart`() {
        assertEquals(Refusal.NONE, directory().admit("n2", 2))

        for (directory in listOf(directory(), PeerDirectory(identity, emptyMap(), nodes, KnownPeers(database)))) {
            assertEquals(Refusal.OTHER_INSTANCE, directory.admit("n2", 20))
            assertEquals(setOf("n2"), directory.refusedNodes)
            assertEquals(Refusal.NONE, directory.admit("n2", 2))
            assertEquals(emptySet(), directory.refusedNodes)
        }
    }

    /** The new node has never met them, and the list does not name them. */
    @Test
    fun `a node that joins learns the instances of founders without a record`() {
        val directory = directory()
        directory.admit("n2", 2)
        assertEquals(mapOf("n1" to 1L, "n2" to 2L), directory.metFounders(nodes.current))

        nodes.offer(NodeList(5, mapOf("n1" to node("n1", 1))))
        assertEquals(mapOf("n2" to 2L), directory.metFounders(nodes.current))

        NodeDatabase.open(path.resolve("joined")).use { joined ->
            val new = identity.copy(nodeId = "later", instanceId = 4)
            val sent = JoinAnswer(directory.founderAddresses(), emptyList(), copies = 3, nodes.current, directory.metFounders(nodes.current))
            val answer = JoinAnswer.of(sent.toResponse())
            new.claim(joined, answer.nodes, answer.metFounders)
            val directoryOfNew = PeerDirectory(new, emptyMap(), StoredNodeList(joined, new), KnownPeers(joined))

            assertEquals(Refusal.OTHER_INSTANCE, directoryOfNew.admit("n2", 20))
            assertEquals(Refusal.NONE, directoryOfNew.admit("n2", 2))
        }
    }

    @Test
    fun `the list decides who can send as soon as it has a record`() {
        val directory = directory()
        nodes.offer(NodeList(5, listOf(node("n2", 2), node("later", 4)).associateBy { it.id }))

        assertEquals(Refusal.OTHER_INSTANCE, directory.admit("n2", 20))
        assertEquals(Refusal.NONE, directory.admit("n2", 2))
        assertEquals(Refusal.NONE, directory.admit("later", 4))
        assertNull(knownPeers["n2"], "the record is enough")
    }

    @Test
    fun `nobody connects to a removed node or listens to it`() {
        val directory = directory()
        nodes.offer(NodeList(5, listOf(node("n2", 2).copy(state = NodeState.REMOVED), ClusterNode("n3", null, 0, state = NodeState.REMOVED)).associateBy { it.id }))

        assertEquals(setOf("n1"), directory.members())
        assertEquals(emptyMap(), directory.reachableNodes())
        for ((id, instance) in mapOf("n2" to 2L, "n3" to 3L)) {
            assertNull(directory.reachableAddress(id))
            assertEquals(Refusal.REMOVED, directory.admit(id, instance))
        }
    }

    private fun directory(settings: Map<String, InetSocketAddress> = emptyMap()) = PeerDirectory(identity, settings, nodes, knownPeers)

    private fun node(id: String, instance: Long, port: Int = 7000) = ClusterNode(id, address(port), instance)

    private fun address(port: Int) = InetSocketAddress.createUnresolved("localhost", port)
}
