package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.NodeOptions
import com.dashbrains.stoneforge.StoneforgeNode
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.raft.NodeId
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.raftGroupId
import com.dashbrains.stoneforge.range.JoinedMembers
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.KnownPeers
import com.dashbrains.stoneforge.storage.NodeDatabase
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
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
    private val remoteMembers = AtomicReference<Map<String, InetSocketAddress?>>(addresses)
    private val receivingMembers = AtomicReference(setOf("n1", "n2"))
    private val received = LinkedBlockingQueue<Received>()
    private val results = LinkedBlockingQueue<Refusal>()
    private val broken = LinkedBlockingQueue<PeerStream>()
    private val skippedNanos = AtomicLong()
    private val connections = newConnections()
    private val waiting = LinkedBlockingQueue<() -> Unit>()
    private var server: Server? = null
    private val database by lazy { NodeDatabase.open(path) }
    private val knownPeers by lazy { KnownPeers(database) }

    @Volatile
    private var isBusy = false

    @AfterTest
    fun close() {
        connections.close()
        stopServer()
        knownPeers.close()
        database.close()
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
        val envelope = PeerEnvelope.newBuilder().setFrom("n1").setTo("n2").setInstanceId(20).setSplitKeysHash(1)
            .addAllMessages(good + PeerMessage.getDefaultInstance() + good).build()

        assertFailsWith<ExecutionException> { deliverToPeer(addresses.getValue("n2"), envelope) }

        assertEquals(listOf(0L, 1L), received.map { (it.message as ReplicaMessage.DataExpired).transferId })
    }

    @Test
    fun `a follower stops waiting for a sent write when the leader goes down`() {
        val splitKeysHash = KeyRange.fingerprint(emptyList())
        startServer("n2", splitKeysHash = splitKeysHash)
        val heartbeat = DefaultRaftModelFactory().createAppendEntriesRequestBuilder()
            .setGroupId(raftGroupId(1)).setSender(NodeId("n2")).setTerm(1)
            .setPreviousLogTerm(0).setPreviousLogIndex(0).setCommitIndex(0).setLogEntries(emptyList())
            .setQuerySequenceNumber(0).setFlowControlSequenceNumber(0).build()

        StoneforgeNode.start(NodeOptions("n1", addresses, path.resolve("follower"))).use { follower ->
            PeerConnections(
                "n2", instanceId = 21, directory = directory("n2") { addresses }, splitKeysHash, System::nanoTime,
                knownInstance = { null }, onResponse = { _, _ -> }, onDisconnect = {},
            ).use { leader ->
                val readyBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (true) {
                    leader.send("n1", rangeId = 1, ReplicaMessage.Raft(heartbeat))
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
    fun `connections follow a member as it joins moves and leaves`() {
        val old = addresses.getValue("n2")
        val message = ReplicaMessage.DataExpired(1)
        val oldClosed = CompletableFuture<Unit>()
        remoteMembers.set(emptyMap())
        startServer("n2", onDisconnect = { oldClosed.complete(Unit) })
        val oldServer = checkNotNull(server)
        assertEquals(null, connections.send("n2", rangeId = 1, message))
        remoteMembers.set(mapOf("n2" to null))
        assertEquals(null, connections.send("n2", rangeId = 1, message))

        remoteMembers.set(mapOf("n2" to old))
        assertEquals(old, awaitMessage().address)

        val moved = localAddresses(listOf("n2")).getValue("n2")
        val movedClosed = CompletableFuture<Unit>()
        try {
            startServer("n2", address = moved, onDisconnect = { movedClosed.complete(Unit) })
            remoteMembers.set(mapOf("n2" to moved))
            connections.refresh()
            oldClosed.get(10, TimeUnit.SECONDS)
            assertEquals(moved, awaitMessage().address)

            remoteMembers.set(emptyMap())
            connections.refresh()
            movedClosed.get(10, TimeUnit.SECONDS)
            assertEquals(null, connections.send("n2", rangeId = 1, message))
        } finally {
            oldServer.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `a refused connection eventually reports a later acceptance`() {
        receivingMembers.set(setOf("n2"))
        startServer("n2")
        assertEquals(Refusal.REMOVED, awaitResponse())
        assertTrue(received.isEmpty())

        receivingMembers.set(setOf("n1", "n2"))
        assertEquals(Refusal.NONE, awaitResponse())
        assertEquals("n1", awaitMessage().sender)
    }

    /** The other node ends the stream with an answer here, not with an error. */
    @Test
    fun `reports the stream of a message as broken when the other node refuses it`() {
        startServer("n2")
        awaitMessage()
        assertTrue(broken.isEmpty())

        receivingMembers.set(setOf("n2"))
        val stream = assertNotNull(connections.send("n2", rangeId = 1, ReplicaMessage.DataExpired(1)))

        assertEquals(stream, broken.poll(10, TimeUnit.SECONDS))
        assertTrue(Refusal.REMOVED in results)
    }

    /** A learner sends nothing by itself, so it would never hear that it was removed. */
    @Test
    fun `a node learns that it was removed even if it has nothing to send`() {
        startServer("n2")
        awaitMessage()
        results.clear()

        receivingMembers.set(setOf("n2"))
        skippedNanos.set(TimeUnit.SECONDS.toNanos(11))

        assertEquals(Refusal.REMOVED, awaitResponse())
    }

    @Test
    fun `a node that only checked once and never sent anything learns that it was removed`() {
        startServer("n2")
        assertEquals(Refusal.NONE, awaitResponse())

        receivingMembers.set(setOf("n2"))
        skippedNanos.set(TimeUnit.SECONDS.toNanos(11))

        assertEquals(Refusal.REMOVED, awaitResponse())
    }

    private fun newConnections() = PeerConnections(
        "n1", instanceId = 20, directory = directory("n1", remoteMembers::get),
        splitKeysHash = 1, nanoTime = { System.nanoTime() + skippedNanos.get() }, knownInstance = { null }, onResponse = { _, response -> results.add(response.refusal) },
        onDisconnect = broken::add,
    )

    private fun directory(nodeId: String, members: () -> Map<String, InetSocketAddress?>) =
        PeerDirectory(founders = setOf("n1", nodeId), emptyMap(), emptyMap(), { JoinedMembers(GroupMembers(members(), emptySet()), areComplete = true) }, { emptyMap() }, System::nanoTime)

    private fun awaitResponse(): Refusal? {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            connections.refresh()
            results.poll(25, TimeUnit.MILLISECONDS)?.let { return it }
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
        startServer("n2", splitKeysHash = 2)

        val arrived = List(20) { sendAndWait(50) }

        assertEquals(emptyList(), arrived.filterNotNull())
    }

    private fun startServer(
        nodeId: String,
        maxUnhandledBytes: Int = 16 * 1024 * 1024,
        splitKeysHash: Long = 1,
        address: InetSocketAddress = addresses.getValue("n2"),
        onDisconnect: () -> Unit = {},
    ) {
        server = NettyServerBuilder.forAddress(address)
            .addTransportFilter(object : ServerTransportFilter() {
                override fun transportTerminated(transportAttrs: Attributes) = onDisconnect()
            })
            .addService(
                PeerService(
                    nodeId, founders = setOf("n1", nodeId), directory = directory(nodeId) { receivingMembers.get().associateWith { null } }, knownPeers = knownPeers,
                    splitKeysHash = splitKeysHash, voters = { emptyMap() }, description = { null }, onStorageFailure = { throw it },
                    maxUnhandledBytes = maxUnhandledBytes,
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
