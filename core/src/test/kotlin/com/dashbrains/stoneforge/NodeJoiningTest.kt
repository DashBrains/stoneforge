package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.JoinAnswer
import com.dashbrains.stoneforge.network.localAddresses
import com.dashbrains.stoneforge.network.proto.JoinRequest
import com.dashbrains.stoneforge.network.proto.JoinResponse
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import com.dashbrains.stoneforge.storage.RangeList
import com.dashbrains.stoneforge.storage.StoredNodeList
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import com.dashbrains.stoneforge.storage.unresolved
import io.grpc.Status
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.grpc.stub.StreamObserver
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NodeJoiningTest {
    @TempDir
    lateinit var directory: Path

    private val addresses = localAddresses(listOf("n1", "n2", "n3", "new", "later"))
    private val founders = addresses.filterKeys { it.startsWith("n") && it != "new" }
    private val splitKeys = listOf(Bytes.ofUtf8("m"))
    private val running = mutableListOf<StoneforgeNode>()

    /** The database of the node that joins, for a power failure while it waits for its answer. */
    @Volatile
    private var open: NodeDatabase? = null

    @AfterTest
    fun close() = running.forEach(StoneforgeNode::close)

    @Test
    fun `a running member adds a new node to the list, and the node runs without any range`() {
        val members = startMajority()
        val new = start(joining("new"))

        for (node in members + new) awaitNode(node, "new")
        assertEquals(addresses.getValue("new").unresolved(), new.nodes.current["new"]?.address)
        assertEquals(emptyList(), new.replicas.ranges)
        val key = Bytes.ofUtf8("a")
        assertEquals(WriteResult.Applied, new.put(key, key).get(20, TimeUnit.SECONDS))
        for (consistency in Consistency.entries) assertEquals(key, new.get(key, consistency).get(20, TimeUnit.SECONDS))
        assertFalse(new.stopped.isDone)

        // It needs the setting only once.
        new.close()
        running -= new
        assertFalse(start(joining("new").copy(joinThrough = null)).stopped.isDone)
    }

    /** The member has to pass on the request, because it does not hold the list of nodes itself. */
    @Test
    fun `a node joins through a member that holds no range`() {
        val members = startMajority()
        val new = start(joining("new"))
        val later = start(joining("later").copy(joinThrough = addresses.getValue("new")))

        for (node in members + new + later) awaitNode(node, "later")
        val key = Bytes.ofUtf8("a")
        assertEquals(WriteResult.Applied, later.put(key, key).get(20, TimeUnit.SECONDS))
    }

    /** The member stores the node, but its answer never arrives. */
    @Test
    fun `a node whose power fails while it joins goes on as the same instance`() {
        val crashed = directory.resolve("crashed")
        val first = mutableListOf<JoinRequest>()
        val interrupted = joining("new")
        withSeed({ request, responses ->
            first += request
            checkNotNull(open).copyAfterPowerLoss(interrupted.dataDirectory, crashed)
            responses.onError(Status.INTERNAL.asException())
        }) {
            NodeDatabase.open(interrupted.dataDirectory).use { database ->
                open = database
                assertFailsWith<IllegalStateException> { interrupted.claimIdentity(database) }
            }
        }

        val restarted = interrupted.copy(dataDirectory = crashed)
        withSeed({ request, responses ->
            assertEquals(first.single(), request)
            responses.answer(request)
        }) {
            NodeDatabase.open(crashed).use { database ->
                assertContains(
                    checkNotNull(assertFailsWith<IllegalStateException> { restarted.copy(joinThrough = null).claimIdentity(database) }.message), "began to join a cluster",
                )

                val identity = restarted.claimIdentity(database)
                assertEquals(first.single().instanceId, identity.instanceId)
                assertFalse(identity.isFounder)
                assertEquals(founders.keys, identity.members)
                assertEquals(founders.mapValues { it.value.unresolved() }, identity.founderAddresses)
                assertEquals(splitKeys, identity.splitKeys)
                assertEquals(emptyList(), RangeList.read(database))
                assertEquals(setOf("new"), StoredNodeList(database, identity).current.activeIds)
            }
        }
    }

    @Test
    fun `a joining node cannot choose the number of copies`() {
        val refusal = assertFailsWith<IllegalArgumentException> { joining("new").copy(copies = 5) }

        assertContains(checkNotNull(refusal.message), "gets the number of copies from it")
    }

    @Test
    fun `a node cannot join with the ID of a founder or of another node`() {
        startMajority()
        start(joining("new")).close()

        for ((id, reason) in mapOf("n3" to "so use a new node ID", "new" to "another data directory")) {
            val options = joining(id).copy(dataDirectory = directory.resolve("empty-$id"))
            val failure = assertFailsWith<IllegalStateException> { StoneforgeNode.start(options).close() }

            assertContains(checkNotNull(failure.message), reason)
            NodeDatabase.open(options.dataDirectory).use { database -> assertNull(NodeIdentity.read(database, id)) }
        }
    }

    /** It would otherwise start as a cluster of its own, although its settings say that it joins another one. */
    @Test
    fun `a node that has created a cluster cannot join another one with the same data`() {
        val alone = NodeOptions("new", mapOf("new" to addresses.getValue("new")), directory.resolve("new"))
        NodeDatabase.open(alone.dataDirectory).use(alone::claimIdentity)

        val failure = assertFailsWith<IllegalStateException> { StoneforgeNode.start(alone.copy(joinThrough = addresses.getValue("n1"))).close() }

        assertContains(checkNotNull(failure.message), "already created a cluster")
    }

    @Test
    fun `a joining node reports when its seed does not answer`() {
        val options = joining("new")

        val failure = assertFailsWith<IllegalStateException> { StoneforgeNode.start(options).close() }

        assertContains(checkNotNull(failure.message), "did not answer or the cluster has no majority")
        NodeDatabase.open(options.dataDirectory).use { database -> assertNull(NodeIdentity.read(database, "new")) }
    }

    @Test
    fun `a joining node asks again while the cluster is unavailable`() {
        var attempts = 0
        withSeed({ request, responses -> if (++attempts < 3) responses.onError(Status.UNAVAILABLE.asException()) else responses.answer(request) }) {
            val options = joining("new")
            NodeDatabase.open(options.dataDirectory).use { database -> assertEquals(founders.keys, options.claimIdentity(database).members) }
        }

        assertEquals(3, attempts)
    }

    @Test
    fun `a node that the stored list excludes does not start`() {
        val options = NodeOptions("n1", founders, directory.resolve("n1"), splitKeys = splitKeys)
        NodeDatabase.open(options.dataDirectory).use { database ->
            val identity = options.claimIdentity(database)
            StoredNodeList(database, identity).use { it.offer(NodeList(9, mapOf("n1" to ClusterNode("n1", null, identity.instanceId, state = NodeState.REMOVED)))) }
        }

        val failure = assertFailsWith<IllegalStateException> { StoneforgeNode.start(options).close() }

        assertContains(checkNotNull(failure.message), "node n1 was removed from the cluster")
    }

    private fun startMajority(): List<StoneforgeNode> =
        listOf("n1", "n2").map { start(NodeOptions(it, founders, directory.resolve(it), splitKeys = splitKeys)) }

    private fun start(options: NodeOptions): StoneforgeNode = StoneforgeNode.start(options).also(running::add)

    private fun awaitNode(node: StoneforgeNode, id: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (id !in node.nodes.current.activeIds) {
            assertTrue(System.nanoTime() < deadline, "the list did not arrive")
            Thread.sleep(20)
        }
    }

    private fun joining(id: String) = NodeOptions(id, mapOf(id to addresses.getValue(id)), directory.resolve(id), joinThrough = addresses.getValue("n1"))

    private fun StreamObserver<JoinResponse>.answer(request: JoinRequest) {
        val node = ClusterNode(request.nodeId, InetSocketAddress.createUnresolved(request.host, request.port), request.instanceId)
        onNext(JoinAnswer(founders, splitKeys, copies = 3, NodeList(5, mapOf(node.id to node))).toResponse())
        onCompleted()
    }

    /** Runs [test] while a stand-in for the member `n1` answers. */
    private fun withSeed(onJoin: (JoinRequest, StreamObserver<JoinResponse>) -> Unit, test: () -> Unit) {
        val service = object : PeerGrpc.PeerImplBase() {
            override fun join(request: JoinRequest, responses: StreamObserver<JoinResponse>) = onJoin(request, responses)
        }
        val server = NettyServerBuilder.forAddress(addresses.getValue("n1")).addService(service).build().start()

        try {
            test()
        } finally {
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)
        }
    }
}
