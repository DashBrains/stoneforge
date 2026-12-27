package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.raft.ReplicaMessage
import io.grpc.Server
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PeerConnectionsTest {

    private val addresses = localAddresses(listOf("n1", "n2"))
    private val received = LinkedBlockingQueue<Received>()
    private val connections = PeerConnections("n1", addresses, splitKeysHash = 1)
    private val waiting = LinkedBlockingQueue<() -> Unit>()
    private var server: Server? = null

    @Volatile
    private var isBusy = false

    @AfterTest
    fun close() {
        connections.close()
        stopServer()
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
            assertEquals(false, connections.send("n2", rangeId = 1, message))
            Thread.sleep(10)
        }

        // Also covers the message that opens the stream.
        startServer("n2")
        val sent = mutableListOf<Long>()
        var id = 1L
        while (sent.size < 10 && id++ < 1_000) {
            if (connections.send("n2", rangeId = 1, ReplicaMessage.DataExpired(id))) sent += id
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
        val senders = List(16) { PeerConnections("n1", addresses, splitKeysHash = 1) }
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

    private fun awaitMessage(seconds: Int = 10): Received {
        repeat(seconds * 10) { sendAndWait(100)?.let { return it } }

        return assertNotNull(null, "no message arrived within $seconds seconds")
    }

    /** A new stream can refuse messages for a moment, even after the first one has arrived. */
    private fun sendAccepted(rangeId: Long, message: ReplicaMessage) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

        while (!connections.send("n2", rangeId, message)) {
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

    private fun startServer(nodeId: String, maxUnhandledBytes: Int = 16 * 1024 * 1024, splitKeysHash: Long = 1) {
        server = NettyServerBuilder.forAddress(addresses.getValue("n2"))
            .addService(
                PeerService(nodeId, members = setOf("n1", nodeId), splitKeysHash, maxUnhandledBytes) { sender, rangeId, message, onHandled ->
                    // First, so that a message which the test has seen already counts as unhandled.
                    if (isBusy) waiting += onHandled else onHandled()
                    received += Received(sender, rangeId, message)
                },
            )
            .build()
            .start()
    }

    private fun stopServer() {
        server?.shutdownNow()?.awaitTermination(5, TimeUnit.SECONDS)
    }

    private data class Received(val sender: String, val rangeId: Long, val message: ReplicaMessage)
}
