package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.NodeOptions
import com.dashbrains.stoneforge.StoneforgeNode
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.raftGroupId
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.KnownPeers
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import com.dashbrains.stoneforge.storage.StoredNodeList
import io.grpc.Attributes
import io.grpc.Server
import io.grpc.ServerTransportFilter
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.message.AppendEntriesSuccessResponse
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PeerConnectionsTest {

    @TempDir
    lateinit var path: Path

    private val addresses = localAddresses(listOf("n1", "n2"))
    private val splitKeys = listOf(Bytes.ofUtf8("m"))
    private val received = LinkedBlockingQueue<Received>()

    /** The lists that came back with answers. */
    private val answered = LinkedBlockingQueue<NodeList>()
    private val broken = LinkedBlockingQueue<PeerStream>()
    private val skippedNanos = AtomicLong()
    private val connections by lazy(::newConnections)
    private val waiting = LinkedBlockingQueue<() -> Unit>()
    private val reports = ConcurrentLinkedQueue<NodeMessage>()
    private var server: Server? = null
    private val databases = mutableListOf<NodeDatabase>()

    /** What the node that sends and the one that receives know about the nodes. */
    private val sending by lazy { TestNode("n1", instanceId = 20) }
    private val receiving by lazy { TestNode("n2", instanceId = 21) }

    @Volatile
    private var isBusy = false

    @AfterTest
    fun close() {
        connections.close()
        stopServer()
        databases.forEach(NodeDatabase::close)
    }

    @Test
    fun `delivers messages again soon after the other node restarts`() {
        startServer("n2")
        assertEquals("n1", awaitMessage().sender)

        repeat(2) {
            stopServer()
            // Long enough that gRPC alone would wait several seconds before its next attempt.
            repeat(60) { sendAndWait(100) }
            received.clear()

            startServer("n2")
            awaitMessage(seconds = 3)
        }
    }

    @Test
    fun `says whether a message is on its way`() {
        val message = ReplicaMessage.DataExpired(1)
        repeat(20) {
            assertEquals(null, connections.send("n2", rangeId = 1, message))
            Thread.sleep(10)
        }

        // Also covers the message that opens the stream.
        startServer("n2")
        val sent = mutableListOf<Long>()
        var id = 1L
        while (sent.size < 10 && id++ < 1_000) {
            if (connections.send("n2", rangeId = 1, ReplicaMessage.DataExpired(id)) != null) sent += id
            Thread.sleep(10)
        }

        assertEquals(10, sent.size)
        val arrived = List(10) { (received.poll(5, TimeUnit.SECONDS)?.message as? ReplicaMessage.DataExpired)?.transferId }
        assertEquals<List<Long?>>(sent, arrived)
        assertEquals(null, received.poll(200, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `each message reaches the range that it is meant for`() {
        startServer("n2")
        awaitMessage()

        for (rangeId in 1L..3L) sendAccepted(rangeId, ReplicaMessage.DataExpired(100L + rangeId))
        val arrived = generateSequence { received.poll(5, TimeUnit.SECONDS) }
            .filter { (it.message as ReplicaMessage.DataExpired).transferId > 100 }.take(3).toList()

        assertEquals(listOf(1L, 2L, 3L), arrived.map { it.rangeId })
        assertEquals(listOf(101L, 102L, 103L), arrived.map { (it.message as ReplicaMessage.DataExpired).transferId })
    }

    /** They are sent faster than they leave, so many of them share a network message. */
    @Test
    fun `messages that wait together all arrive in order`() {
        startServer("n2")
        awaitMessage()

        repeat(5_000) { sendAccepted(rangeId = it % 3L + 1, ReplicaMessage.DataExpired(100L + it)) }
        val arrived = generateSequence { received.poll(5, TimeUnit.SECONDS) }
            .filter { (it.message as ReplicaMessage.DataExpired).transferId >= 100 }.take(5_000).toList()

        assertEquals(List(5_000) { 100L + it }, arrived.map { (it.message as ReplicaMessage.DataExpired).transferId })
        assertEquals(List(5_000) { it % 3L + 1 }, arrived.map { it.rangeId })
    }

    @Test
    fun `a message that cannot be read does not harm those before it and drops those behind it`() {
        startServer("n2")
        val good = List(2) { PeerMessageCodec.encode(rangeId = 1, ReplicaMessage.DataExpired(it.toLong())) }
        val envelope = PeerEnvelope.newBuilder().setFrom("n1").setTo("n2").setInstanceId(20).setPlacementHash(identityOf("n1").placementHash())
            .addAllMessages(good + PeerMessage.getDefaultInstance() + good).build()

        assertFailsWith<ExecutionException> { deliverToPeer(addresses.getValue("n2"), envelope) }

        assertEquals(listOf(0L, 1L), received.map { (it.message as ReplicaMessage.DataExpired).transferId })
    }

    @Test
    fun `a follower stops waiting for a sent write when the leader goes down`() {
        val placementHash = identityOf("n1", splitKeys = emptyList()).placementHash()
        startServer("n2", splitKeys = emptyList())
        val heartbeat = DefaultRaftModelFactory().createAppendEntriesRequestBuilder()
            .setGroupId(raftGroupId(1)).setSender(ReplicaId("n2", 0)).setTerm(1)
            .setPreviousLogTerm(0).setPreviousLogIndex(0).setCommitIndex(0).setLogEntries(emptyList())
            .setQuerySequenceNumber(0).setFlowControlSequenceNumber(0).build()

        StoneforgeNode.start(NodeOptions("n1", addresses, path.resolve("follower"))).use { follower ->
            PeerConnections(
                "n2", instanceId = 21, directory = receiving.directory(settings = addresses), placementHash, System::nanoTime,
                nodes = { NodeList.EMPTY }, onNodeList = {}, onDisconnect = {},
            ).use { leader ->
                val readyBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (true) {
                    leader.send("n1", rangeId = 1, ReplicaMessage.Raft(heartbeat, receiver = 0))
                    val reply = received.poll(50, TimeUnit.MILLISECONDS)?.message as? ReplicaMessage.Raft
                    if (reply?.message is AppendEntriesSuccessResponse) break
                    assertTrue(System.nanoTime() < readyBy, "the follower never acknowledged the leader")
                }

                val write = follower.put(Bytes.ofUtf8("key"), Bytes.ofUtf8("value"))
                val receivedBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (received.poll(50, TimeUnit.MILLISECONDS)?.message !is ReplicaMessage.ChangeRequest) {
                    assertTrue(System.nanoTime() < receivedBy, "the leader never received the forwarded write")
                }
                assertFalse(write.isDone, "the write already ended before the disconnect")
                checkNotNull(server).shutdownNow()

                assertIs<StoreException.OutcomeUnknown>(write.handle { _, failure -> failure }.get(3, TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun `messages arrive while a range has not handled its last one`() {
        isBusy = true
        startServer("n2")
        awaitMessage()

        val arrived = List(10) {
            sendAccepted(rangeId = 1, ReplicaMessage.DataExpired(1))
            received.poll(5, TimeUnit.SECONDS)
        }

        assertEquals(10, arrived.filterNotNull().size)
        // The connection can need more than one message until the first arrives.
        assertTrue(waiting.size >= 11, "only ${waiting.size} messages were unhandled")
    }

    @Test
    fun `a node takes no more messages while the unhandled ones are too large`() {
        isBusy = true
        startServer("n2", maxUnhandledBytes = 1)
        awaitMessage()

        val arrived = List(10) { sendAndWait(50) }
        assertEquals(emptyList(), arrived.filterNotNull())

        isBusy = false
        checkNotNull(waiting.poll())()
        awaitMessage(seconds = 3)
    }

    /** A node that cannot keep up with the reports would otherwise collect them without a limit. */
    @Test
    fun `a node takes no more reports while the unhandled ones are too large`() {
        startServer("n2", maxUnhandledBytes = 1)
        awaitMessage()
        isBusy = true

        repeat(10) {
            connections.send("n2", NodeMessage.HoldingsAck(incarnation = 1, revision = it.toLong()))
            Thread.sleep(50)
        }
        assertEquals(1, reports.size)

        isBusy = false
        checkNotNull(waiting.poll())()
        awaitMessage(seconds = 3)
    }

    /** The failure can arrive while the stream still opens, which takes many fast attempts to hit. */
    @Test
    fun `reaches a node that refused every stream before`() {
        val refusing = NettyServerBuilder.forAddress(addresses.getValue("n2")).build().start()
        val senders = List(16) { newConnections() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        senders.map { sender ->
            thread {
                while (System.nanoTime() < deadline) {
                    sender.send("n2", rangeId = 1, ReplicaMessage.DataExpired(1))
                    // Lets the thread that reports the failure have the lock.
                    LockSupport.parkNanos(20_000)
                }
            }
        }.forEach(Thread::join)
        refusing.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)

        startServer("n2")
        val missing = senders.indices.map { it.toLong() }.toMutableSet()
        var attempts = 0
        while (missing.isNotEmpty() && attempts++ < 100) {
            missing.forEach { id -> senders[id.toInt()].send("n2", rangeId = 1, ReplicaMessage.DataExpired(id)) }
            Thread.sleep(100)
            generateSequence(received::poll).forEach { missing -= (it.message as ReplicaMessage.DataExpired).transferId }
        }
        senders.forEach(PeerConnections::close)

        assertEquals(emptySet(), missing)
    }

    @Test
    fun `a node refuses messages meant for another one`() {
        startServer("n3")

        val arrived = List(20) { sendAndWait(50) }

        assertEquals(emptyList(), arrived.filterNotNull())
    }

    @Test
    fun `connections follow a node as it joins moves and leaves`() {
        val old = addresses.getValue("n2")
        val message = ReplicaMessage.DataExpired(1)
        val oldClosed = CompletableFuture<Unit>()
        val follower = newConnections(settings = emptyMap())
        val awaitArrival = {
            (1..100).firstNotNullOf {
                follower.send("n2", rangeId = 1, message)
                received.poll(100, TimeUnit.MILLISECONDS)
            }
        }
        receiving.learn(4, "n1" to null, "n2" to null)
        startServer("n2", onDisconnect = { oldClosed.complete(Unit) })
        val oldServer = checkNotNull(server)
        assertEquals(null, follower.send("n2", rangeId = 1, message))
        sending.learn(1, "n1" to null, "n2" to null)
        assertEquals(null, follower.send("n2", rangeId = 1, message))

        sending.learn(2, "n1" to null, "n2" to old)
        assertEquals(old, awaitArrival().address)

        val moved = localAddresses(listOf("n2")).getValue("n2")
        val movedClosed = CompletableFuture<Unit>()
        try {
            startServer("n2", address = moved, onDisconnect = { movedClosed.complete(Unit) })
            sending.learn(3, "n1" to null, "n2" to moved)
            follower.refresh()
            oldClosed.get(10, TimeUnit.SECONDS)
            assertEquals(moved, awaitArrival().address)

            sending.learn(5, "n1" to null, "n2" to moved, removed = setOf("n2"))
            follower.refresh()
            movedClosed.get(10, TimeUnit.SECONDS)
            assertEquals(null, follower.send("n2", rangeId = 1, message))
        } finally {
            follower.close()
            oldServer.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    /** The receiver knows the sender only from the list that the sender brings along. */
    @Test
    fun `a node that is unknown introduces itself with a newer list`() {
        receiving.learn(1, "n2" to null)
        startServer("n2", founders = setOf("n2"))
        assertEquals(emptyList(), List(20) { sendAndWait(50) }.filterNotNull(), "the receiver listens to a stranger")

        sending.learn(2, "n1" to null, "n2" to null)
        assertEquals("n1", awaitMessage().sender)
        assertEquals(2, receiving.nodes.current.version)
    }

    /** Nothing else has to be sent, because a node that keeps no range may have nothing to say. */
    @Test
    fun `a new list reaches the other node at once and over a new stream`() {
        startServer("n2")
        for (version in 1L..3L) {
            sending.learn(version, "n1" to null, "n2" to null)
            awaitCondition("version $version") { receiving.nodes.current.version == version }
        }

        stopServer()
        sending.learn(4, "n1" to null, "n2" to null)
        startServer("n2")
        awaitCondition("version 4") { receiving.nodes.current.version == 4L }
        assertTrue(received.isEmpty(), "a list went to a replica")
    }

    @Test
    fun `an answer brings a newer list back`() {
        receiving.learn(7, "n1" to null, "n2" to null)
        startServer("n2")

        assertEquals(7, awaitAnswer { true }?.version)
    }

    /** The other node ends the stream with an answer here, not with an error. */
    @Test
    fun `reports the stream of a message as broken when the other node refuses it`() {
        startServer("n2")
        awaitMessage()
        assertTrue(broken.isEmpty())

        receiving.learn(2, "n1" to null, "n2" to null, removed = setOf("n1"))
        val stream = assertNotNull(connections.send("n2", rangeId = 1, ReplicaMessage.DataExpired(1)))

        assertEquals(stream, broken.poll(10, TimeUnit.SECONDS))
        assertEquals(true, awaitAnswer { true }?.get("n1")?.isRemoved)
    }

    /** A learner sends nothing by itself, so it would never hear that it was removed. */
    @Test
    fun `a node learns that it was removed even if it has nothing to send`() {
        startServer("n2")
        awaitMessage()

        receiving.learn(2, "n1" to null, "n2" to null, removed = setOf("n1"))
        skippedNanos.set(TimeUnit.SECONDS.toNanos(11))

        assertNotNull(awaitAnswer { it["n1"]?.isRemoved == true })
    }

    @Test
    fun `a node that only checked once and never sent anything learns that it was removed`() {
        receiving.learn(1, "n1" to null, "n2" to null)
        startServer("n2")
        assertNotNull(awaitAnswer { it["n1"]?.isRemoved == false })

        receiving.learn(2, "n1" to null, "n2" to null, removed = setOf("n1"))
        skippedNanos.set(TimeUnit.SECONDS.toNanos(11))

        assertNotNull(awaitAnswer { it["n1"]?.isRemoved == true })
    }

    private fun newConnections(settings: Map<String, InetSocketAddress> = addresses) = PeerConnections(
        "n1", instanceId = 20, directory = sending.directory(settings),
        placementHash = identityOf("n1").placementHash(), nanoTime = { System.nanoTime() + skippedNanos.get() },
        nodes = { sending.nodes.current }, onNodeList = answered::add, onDisconnect = broken::add,
    )

    private inner class TestNode(id: String, private val instanceId: Long) {
        private val identity = NodeIdentity(id, setOf("n1", "n2"), emptyList(), instanceId)
        private val database = NodeDatabase.open(path.resolve(id)).also(databases::add)
        val nodes = StoredNodeList(database, identity)

        fun directory(settings: Map<String, InetSocketAddress> = emptyMap(), founders: Set<String> = identity.members) =
            PeerDirectory(identity.copy(members = founders), settings, nodes, KnownPeers(database))

        fun learn(version: Long, vararg known: Pair<String, InetSocketAddress?>, removed: Set<String> = emptySet()) =
            nodes.offer(NodeList(version, known.associate { (id, address) -> id to ClusterNode(id, address, if (id == "n1") 20 else 21, if (id in removed) NodeState.REMOVED else NodeState.ACTIVE) }))
    }

    private fun awaitCondition(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "$what did not arrive within 10 seconds" }
            connections.refresh()
            Thread.sleep(20)
        }
    }

    private fun awaitAnswer(isExpected: (NodeList) -> Boolean): NodeList? {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            connections.refresh()
            answered.poll(25, TimeUnit.MILLISECONDS)?.takeIf(isExpected)?.let { return it }
        }

        return null
    }

    private fun awaitMessage(seconds: Int = 10): Received {
        repeat(seconds * 10) { sendAndWait(100)?.let { return it } }

        return assertNotNull(null, "no message arrived within $seconds seconds")
    }

    /** A new stream can refuse messages for a moment, even after the first one has arrived. */
    private fun sendAccepted(rangeId: Long, message: ReplicaMessage) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

        while (connections.send("n2", rangeId, message) == null) {
            check(System.nanoTime() < deadline) { "the connection accepted no message within 10 seconds" }
            Thread.sleep(1)
        }
    }

    private fun sendAndWait(millis: Long): Received? {
        connections.send("n2", rangeId = 1, ReplicaMessage.DataExpired(1))

        return received.poll(millis, TimeUnit.MILLISECONDS)
    }

    /** The two nodes would look for some keys in different ranges. */
    @Test
    fun `a node refuses messages from one with other split keys`() {
        startServer("n2", splitKeys = emptyList())

        val arrived = List(20) { sendAndWait(50) }

        assertEquals(emptyList(), arrived.filterNotNull())
    }

    /** The founders are always the same here, because they are part of the hash as well. */
    private fun identityOf(id: String, splitKeys: List<Bytes> = this.splitKeys) = NodeIdentity(id, setOf("n1", "n2"), splitKeys)

    private fun startServer(
        nodeId: String,
        maxUnhandledBytes: Int = 16 * 1024 * 1024,
        splitKeys: List<Bytes> = this.splitKeys,
        address: InetSocketAddress = addresses.getValue("n2"),
        founders: Set<String> = setOf("n1", nodeId),
        onDisconnect: () -> Unit = {},
    ) {
        server = NettyServerBuilder.forAddress(address)
            .addTransportFilter(object : ServerTransportFilter() {
                override fun transportTerminated(transportAttrs: Attributes) = onDisconnect()
            })
            .addService(
                PeerService(
                    identity = identityOf(nodeId, splitKeys), directory = receiving.directory(founders = founders), nodes = { receiving.nodes.current },
                    onJoin = { error("nobody joins here") }, onStorageFailure = { throw it }, maxUnhandledBytes = maxUnhandledBytes,
                    onNodeMessage = { _, message, onHandled ->
                        if (message is NodeMessage.Nodes) receiving.nodes.offer(message.list) else reports += message
                        if (isBusy) waiting += onHandled else onHandled()
                    },
                ) { sender, rangeId, message, onHandled ->
                    // First, so that a message which the test has seen already counts as unhandled.
                    if (isBusy) waiting += onHandled else onHandled()
                    received += Received(sender, rangeId, message, address)
                },
            )
            .build()
            .start()
    }

    private fun stopServer() {
        server?.shutdownNow()?.awaitTermination(5, TimeUnit.SECONDS)
    }

    private data class Received(val sender: String, val rangeId: Long, val message: ReplicaMessage, val address: InetSocketAddress)
}
