package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.raft.LogOperation
import com.dashbrains.stoneforge.raft.RangeRead
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteRangesTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `a caller waits for the new location after a remote range says the key moved`() = cluster().use { cluster ->
        val range = cluster.ranges.first()
        val leader = cluster.awaitLeader(range)
        val asking = cluster.askingNode()
        val key = bytes("b")
        val value = bytes("remote")
        cluster.await(cluster.awaitLeader(range).store.put(key, value))
        cluster.waitForLocation(asking, key)
        cluster.network.dropNodeMessage = { _, to, message -> to == asking.id && message is NodeMessage.Holdings }

        cluster.await(leader.store.split(bytes("aa")))
        val read = asking.store.get(key)
        val write = asking.store.put(key, value)
        assertTrue(cluster.loop.runUntil(2_000) { cluster.traffic.remoteMoved >= 2 })
        cluster.loop.runFor(300)
        assertFalse(read.isDone)
        assertFalse(write.isDone)
        assertEquals(range.id, asking.replicas.locations.rangeOf(key)?.range?.id)

        cluster.network.dropNodeMessage = { _, _, _ -> false }
        assertEquals(value, cluster.await(read))
        assertEquals(WriteResult.Applied, cluster.await(write))
        assertTrue(cluster.traffic.lostReports > 0)
    }

    @Test
    fun `a remote write is sent once when its leader dies after applying it`() = cluster().use { cluster ->
        val range = cluster.ranges.first()
        val leader = cluster.awaitLeader(range)
        val asking = cluster.askingNode()
        val key = bytes("b")
        val value = bytes("committed")
        cluster.waitForLocation(asking, key)
        cluster.network.dropMessage = { from, to, _, message ->
            from == leader.id && to == asking.id && message is ReplicaMessage.ChangeAnswer
        }
        var requests = 0
        cluster.traffic.onSend = { from, _, rangeId, message ->
            if (from == asking.id && rangeId == range.id && message is ReplicaMessage.ChangeRequest) requests++
        }

        val write = asking.store.put(key, value)
        val holder = cluster.runningNodes.first { it != leader && range in it.replicas.ranges }
        assertTrue(cluster.loop.runUntil(2_000) { holder.store.get(key, Consistency.EVENTUAL).getNow(null) == value })
        assertFalse(write.isDone)
        cluster.crash(leader.id)
        assertTrue(cluster.loop.runUntil(900, write::isDone))
        assertIs<StoreException.OutcomeUnknown>(failureOf(write))

        val nextLeader = cluster.awaitLeader(range)
        assertEquals(value, cluster.await(nextLeader.store.get(key)))
        assertEquals(1, requests)
    }

    /** The answer would get lost, and the outcome would be unknown. */
    @Test
    fun `a change waits until its leader has a connection to the caller`() = cluster().use { cluster ->
        val range = cluster.ranges.first()
        val asking = cluster.askingNode()
        val key = bytes("b")
        cluster.network.dropNodeMessage = { _, to, _ -> to == asking.id }
        val leader = cluster.awaitLeader(range)
        cluster.network.dropMessage = { from, to, _, _ -> from == leader.id && to == asking.id }
        cluster.network.dropNodeMessage = { from, to, _ -> from == leader.id && to == asking.id }
        // It hears of the leader from the other holders.
        cluster.waitForLocation(asking, key)
        assertFalse(leader.id in asking.replicas.locations.holdersOf(range.id), "the leader has reported already")

        var requests = 0
        cluster.traffic.onSend = { from, _, _, message -> if (from == asking.id && message is ReplicaMessage.ChangeRequest) requests++ }
        val write = asking.store.put(key, key)
        cluster.loop.runFor(500)
        assertEquals(0, requests)
        assertFalse(write.isDone)

        cluster.network.dropMessage = { _, _, _, _ -> false }
        cluster.network.dropNodeMessage = { _, _, _ -> false }
        assertEquals(WriteResult.Applied, cluster.await(write))
    }

    @Test
    fun `a node without locations waits for a full report and times out if none arrives`() = cluster().use { cluster ->
        val asking = cluster.askingNode()
        val key = bytes("b")
        cluster.network.dropNodeMessage = { _, to, message -> to == asking.id && message is NodeMessage.Holdings }
        val leader = cluster.awaitLeader(cluster.ranges.first())
        cluster.await(leader.store.put(key, key))
        assertNull(asking.replicas.locations.rangeOf(key))

        val unavailable = asking.store.get(key)
        cluster.loop.runFor(700)
        assertFalse(unavailable.isDone)
        assertTrue(cluster.loop.runUntil(7_400, unavailable::isDone))
        assertIs<StoreException.Unavailable>(failureOf(unavailable))

        val waiting = asking.store.get(key)
        cluster.network.dropNodeMessage = { _, _, _ -> false }
        assertEquals(key, cluster.await(waiting))
        assertTrue(cluster.traffic.lostReports > 0)
    }

    @Test
    fun `a scan and a batch read cross local gaps in key order`() = cluster().use { cluster ->
        val asking = cluster.askingNode()
        val keys = listOf("b", "d", "f", "h", "j").map(::bytes)
        for (key in keys) assertEquals(WriteResult.Applied, cluster.await(asking.store.put(key, key)))

        val scans = generateSequence(Bytes.EMPTY) { start ->
            cluster.await(asking.store.scan(Scan(start, end = null, limit = 10))).nextKey
        }.toList()
        assertEquals(listOf(Bytes.EMPTY) + keys.drop(1), scans)
        val scanned = scans.flatMap { start -> cluster.await(asking.store.scan(Scan(start, end = null, limit = 10))).entries }
        assertEquals(keys, scanned.map { it.key })
        assertEquals(keys.reversed(), cluster.await(asking.store.getMany(keys.reversed())))
        assertTrue(cluster.traffic.remoteReads > 0)
    }

    @Test
    fun `remote reads preserve the order of bounds larger than any stored key`() = cluster().use { cluster ->
        val asking = cluster.askingNode()
        val stored = bytes("c")
        cluster.await(asking.store.put(stored, stored))
        val start = Bytes.of(ByteArray(Write.MAX_BYTES + 8) { 'b'.code.toByte() })
        val end = Bytes.of(ByteArray(Write.MAX_BYTES + 8).apply { this[0] = 'c'.code.toByte() })

        assertNull(cluster.await(asking.store.get(start)))
        val page = cluster.await(asking.store.scan(Scan(start, end, limit = 10)))
        assertEquals(listOf(stored), page.entries.map { it.value })
        assertNull(page.nextKey)
    }

    @Test
    fun `best effort reads can use a single holder and strong reads still need a quorum`() = cluster().use { cluster ->
        val range = cluster.ranges.first()
        val leader = cluster.awaitLeader(range)
        val key = bytes("b")
        val asking = cluster.askingNode()
        cluster.await(leader.store.put(key, key))
        cluster.waitForLocation(asking, key)
        cluster.loop.runFor(300)
        val holders = cluster.runningNodes.filter { range in it.replicas.ranges }
        val remaining = holders.first { it != leader }
        holders.filter { it != remaining }.forEach { cluster.crash(it.id) }

        val weak = asking.store.get(key, Consistency.BEST_EFFORT)
        val strong = asking.store.get(key, Consistency.STRONG)
        assertTrue(cluster.loop.runUntil(2_100, weak::isDone))
        assertEquals(key, weak.join())
        assertTrue(cluster.loop.runUntil(8_000, strong::isDone))
        assertIs<StoreException.Unavailable>(failureOf(strong))
        Unit
    }

    @Test
    fun `a late best effort answer can win while other holders are being tried`() = cluster().use { cluster ->
        val range = cluster.ranges.first()
        val leader = cluster.awaitLeader(range)
        val asking = cluster.askingNode()
        val key = bytes("b")
        cluster.await(leader.store.put(key, key))
        cluster.waitForLocation(asking, key)
        cluster.extraDelayMillis = { from, to -> if (from == leader.id && to == asking.id) 1_350L else 0L }
        cluster.network.dropMessage = { from, to, _, message ->
            from == asking.id && to != leader.id && message is ReplicaMessage.ReadRequest
        }

        val call = asking.store.get(key, Consistency.BEST_EFFORT)

        assertTrue(cluster.loop.runUntil(1_900, call::isDone), "the first holder's answer was lost")
        assertEquals(key, call.join())
    }

    /** Each attempt lasts about a second. An overloaded cluster would otherwise answer reads only where the data is. */
    @Test
    fun `a strong read takes an answer that comes after it asked the next node`() = cluster().use { cluster ->
        val leader = cluster.awaitLeader(cluster.ranges.first())
        val asking = cluster.askingNode()
        val key = bytes("b")
        cluster.await(leader.store.put(key, key))
        cluster.waitForLocation(asking, key)
        cluster.extraDelayMillis = { from, to -> if (asking.id in listOf(from, to)) 650 else 0 }

        val read = asking.store.get(key)

        assertTrue(cluster.loop.runUntil(8_100, read::isDone))
        assertEquals(key, read.join())
    }

    /** The replacement of a node waits only if it can tell this failure from others. */
    @Test
    fun `a remote read of the list of nodes fails as unavailable`() = cluster().use { cluster ->
        cluster.awaitRegistration()
        cluster.network.silentRanges = setOf(KeyRange.CLUSTER.id)
        var failure: Throwable? = null

        cluster.askingNode().replicas.readNodes().whenComplete { _, cause -> failure = cause }

        assertTrue(cluster.loop.runUntil(8_200) { failure != null })
        assertIs<StoreException.Unavailable>(failure)
        Unit
    }

    @Test
    fun `all holders down leaves unsent writes and reads unavailable`() = cluster().use { cluster ->
        val range = cluster.ranges.first()
        val key = bytes("b")
        val asking = cluster.askingNode()
        cluster.awaitLeader(range)
        cluster.waitForLocation(asking, key)
        cluster.runningNodes.filter { range in it.replicas.ranges }.forEach { cluster.crash(it.id) }

        val read = asking.store.get(key, Consistency.EVENTUAL)
        val write = asking.store.put(key, key)
        assertTrue(cluster.loop.runUntil(8_100) { read.isDone && write.isDone })
        assertIs<StoreException.Unavailable>(failureOf(read))
        assertIs<StoreException.Unavailable>(failureOf(write))
        Unit
    }

    @Test
    fun `a node without the requested replica refuses reads and changes`() = cluster().use { cluster ->
        val receiver = cluster.askingNode()
        val answers = mutableListOf<ReplicaMessage.CallFailed>()
        cluster.traffic.onSend = { from, _, _, message ->
            if (from == receiver.id && message is ReplicaMessage.CallFailed) answers += message
        }
        val key = bytes("b")
        val change = LogOperation.Split(key, 10)
        val requests = listOf(
            ReplicaMessage.ChangeRequest(1, change),
            ReplicaMessage.ReadRequest(2, Consistency.STRONG, 10, RangeRead.Keys(listOf(key))),
        )

        for (request in requests) receiver.replicas.receive("n1", cluster.ranges.first().id, request) {}

        assertEquals(listOf(ReplicaMessage.CallFailed(1, true), ReplicaMessage.CallFailed(2, true)), answers)
        assertEquals(2, cluster.traffic.holderRefusals)
    }

    private fun cluster() = SimulatedCluster(
        seed = 6, directory, nodeCount = 5, splitKeys = listOf("d", "f", "h", "j").map(::bytes), copies = 3,
    )

    private fun SimulatedCluster.askingNode() = checkNotNull(node("n5"))

    private fun SimulatedCluster.waitForLocation(node: SimulatedNode, key: Bytes) {
        assertTrue(loop.runUntil(2_000) { node.replicas.locations.rangeOf(key)?.leader != null })
    }

    private fun failureOf(call: CompletableFuture<*>): Throwable = call.exceptionNow()

    private fun bytes(value: String) = Bytes.ofUtf8(value)
}
