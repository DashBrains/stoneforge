package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.proto.ClusterNodeRecord
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import org.junit.jupiter.api.Assertions.assertSame
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs

class NodeRegistryTest {

    /** What the cluster range holds. Each write that changes it is an entry of its log. */
    private val records = sortedMapOf<Bytes, Bytes>()
    private var version = 0L
    private val learned = mutableListOf<NodeList>()

    /** Runs once, before the next write takes effect. */
    private var beforeWrite: () -> Unit = {}
    private var writeFailure: Exception? = null

    private val registry = NodeRegistry(
        setOf("n1", "n2"), copies = 2, read = { CompletableFuture.completedFuture(list()) }, write = ::apply, onRead = learned::add,
    )

    @Test
    fun `a founder registers itself and a new node joins`() {
        assertEquals(node("n1", 1), registry.register(node("n1", 1)).join()["n1"])
        val joined = registry.join(node("n4", 4)).join()

        assertEquals(setOf("n1", "n4"), joined.activeIds)
        assertEquals(2, joined.version)
        assertSame(joined, learned.last(), "the node has to know the list before others hear of it")
    }

    @Test
    fun `repeating a call changes nothing`() {
        repeat(3) {
            registry.register(node("n1", 1)).join()
            registry.join(node("n4", 4)).join()
        }

        assertEquals(2, version)
    }

    @Test
    fun `a node can change its address but not its data directory`() {
        registry.join(node("n4", 4)).join()

        assertEquals(node("n4", 4, port = 7001), registry.join(node("n4", 4, port = 7001)).join()["n4"])
        assertRefused(node("n4", 5), "another data directory")
        assertEquals(4, registry.register(node("n4", 5)).join()["n4"]?.instanceId, "the caller learns that it has lost its data")
    }

    @Test
    fun `a founder ID and a removed ID cannot join`() {
        assertRefused(node("n1", 1), "nodes that create the cluster")
        registry.join(node("n4", 4)).join()
        registry.remove("n4").join()

        assertRefused(node("n4", 4), "was removed")
        assertEquals(true, registry.register(node("n4", 4)).join()["n4"]?.isRemoved)
    }

    @Test
    fun `a founder that never registered cannot do so after its removal`() {
        registry.remove("n2").join()

        assertEquals(true, registry.register(node("n2", 2)).join()["n2"]?.isRemoved)
        registry.remove("n2").join()
        assertEquals(1, version)
    }

    /** Both read the list before either has written. */
    @Test
    fun `only one of two nodes with the same ID can join`() {
        beforeWrite = { registry.join(node("n4", 5)).join() }

        val failure = registry.join(node("n4", 4)).handle { _, failure -> failure }.join()

        assertContains(assertIs<JoinRefused>(failure).message.orEmpty(), "another data directory")
        assertEquals(5, list()["n4"]?.instanceId)
    }

    @Test
    fun `a node that leaves can still change its address, and only its removal follows`() {
        registry.register(node("n1", 1)).join()
        registry.register(node("n2", 2)).join()
        registry.join(node("n4", 4)).join()
        assertEquals(NodeState.LEAVING, registry.leave("n4").join()["n4"]?.state)

        val moved = registry.register(node("n4", 4, port = 7001)).join()["n4"]
        assertEquals(node("n4", 4, port = 7001).copy(state = NodeState.LEAVING), moved)
        assertEquals(moved, registry.join(node("n4", 4, port = 7001)).join()["n4"])

        assertEquals(NodeState.REMOVED, registry.remove("n4").join()["n4"]?.state)
        assertEquals(NodeState.REMOVED, registry.leave("n4").join()["n4"]?.state)
    }

    @Test
    fun `a founder that never registered can leave`() {
        registry.register(node("n1", 1)).join()
        registry.join(node("n4", 4)).join()
        assertEquals(NodeState.LEAVING, registry.leave("n2").join()["n2"]?.state)
    }

    @Test
    fun `refusing an unknown node or too few active nodes leaves the list alone`() {
        registry.register(node("n1", 1)).join()
        registry.join(node("n4", 4)).join()
        val before = list()

        val unknown = registry.leave("unknown").handle { _, failure -> failure }.join()
        val tooFew = registry.leave("n4").handle { _, failure -> failure }.join()

        assertContains(assertIs<IllegalArgumentException>(unknown).message.orEmpty(), "unknown")
        assertContains(assertIs<IllegalArgumentException>(tooFew).message.orEmpty(), "needs 2 other active nodes")
        assertContains(tooFew.message.orEmpty(), "a new node must join first")
        assertEquals(before, list())
    }

    @Test
    fun `two concurrent requests cannot both count the other node as active`() {
        registry.register(node("n1", 1)).join()
        registry.register(node("n2", 2)).join()
        registry.join(node("n4", 4)).join()
        beforeWrite = { registry.leave("n4").join() }

        val refusal = registry.leave("n2").handle { _, failure -> failure }.join()

        assertIs<IllegalArgumentException>(refusal)
        assertEquals(NodeState.LEAVING, list()["n4"]?.state)
        assertEquals(NodeState.ACTIVE, list()["n2"]?.state)
    }

    @Test
    fun `an address cannot bring back a node that is removed meanwhile`() {
        registry.join(node("n4", 4)).join()
        beforeWrite = { registry.remove("n4").join() }

        assertEquals(true, registry.register(node("n4", 4, port = 7001)).join()["n4"]?.isRemoved)
    }

    /** The write may still take effect, so only a new look at the list can tell what to do. */
    @Test
    fun `an unknown outcome ends the call`() {
        writeFailure = StoreException.OutcomeUnknown()

        assertIs<StoreException.OutcomeUnknown>(registry.join(node("n4", 4)).handle { _, failure -> failure }.join())
        writeFailure = null
        assertEquals(setOf("n4"), registry.join(node("n4", 4)).join().activeIds)
    }

    private fun assertRefused(node: ClusterNode, reason: String) {
        val failure = registry.join(node).handle { _, failure -> failure }.join()

        assertContains(assertIs<JoinRefused>(failure).message.orEmpty(), reason)
    }

    private fun apply(write: Write): CompletableFuture<WriteResult> {
        beforeWrite.also { beforeWrite = {} }()
        writeFailure?.let { return CompletableFuture.failedFuture(it) }

        val failed = write.conditions.firstOrNull { records[it.key] != it.expectedValue }
        if (failed != null) return CompletableFuture.completedFuture(WriteResult.ConditionFailed(failed.key))
        for (mutation in write.mutations) records[mutation.key] = assertIs<Mutation.Put>(mutation).value
        version++

        return CompletableFuture.completedFuture(WriteResult.Applied)
    }

    private fun list() = NodeList(version, records.values.map { ClusterNode.of(ClusterNodeRecord.parseFrom(it.toByteArray())) }.associateBy(ClusterNode::id))

    private fun node(id: String, instance: Long, port: Int = 7000) = ClusterNode(id, InetSocketAddress.createUnresolved(id, port), instance)
}
