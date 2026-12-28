package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletionException
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Three nodes with four ranges, and faults at chosen moments. */
class RangeSimulationTest {

    @TempDir
    lateinit var directory: Path

    private val cluster by lazy { SimulatedCluster(seed = 1, directory, splitKeys = listOf("b", "c", "d").map(Bytes::ofUtf8)) }
    private val value = Bytes.ofUtf8("value")

    @AfterTest
    fun close() = cluster.close()

    @Test
    fun `following the pages of a scan finds every key of every range`() {
        val keys = listOf("a1", "a2", "a3", "b", "b1", "d", "e").map(Bytes::ofUtf8)
        keys.forEach(::put)

        for (limit in 1..4) {
            val pages = generateSequence(scan(Bytes.EMPTY, limit)) { page -> page.nextKey?.let { scan(it, limit) } }.toList()

            assertEquals(keys, pages.flatMap { page -> page.entries.map { it.key } }, "with pages of $limit")
            assertTrue(pages.any { it.entries.isEmpty() && it.nextKey == Bytes.ofUtf8("d") }, "the empty range has no page")
        }
    }

    @Test
    fun `a write over a boundary has no effect on any node`() {
        put(Bytes.ofUtf8("a"))
        val crossing = listOf(
            Write(listOf("a", "b").map { Mutation.Put(Bytes.ofUtf8(it), Bytes.ofUtf8("half")) }),
            Write(listOf(Mutation.Delete(Bytes.ofUtf8("a")), Mutation.Delete(Bytes.ofUtf8("z")))),
            Write(listOf(Mutation.Put(Bytes.ofUtf8("a"), Bytes.ofUtf8("half"))), listOf(Condition(Bytes.ofUtf8("d"), expectedValue = null))),
        )

        for (node in cluster.runningNodes) {
            for (write in crossing) {
                val failure = assertFailsWith<CompletionException> { cluster.await(node.store.write(write)) }
                assertEquals(Bytes.ofUtf8("b"), assertIs<StoreException.CrossesRanges>(failure.cause).splitKey)
            }
        }
        cluster.loop.runFor(5_000)

        for (node in cluster.runningNodes) assertEquals(listOf(Entry(Bytes.ofUtf8("a"), value)), contents(node))
    }

    @Test
    fun `a node that fell far behind in one range fetches only that one, also after a crash`() {
        val (first, second, _, last) = cluster.ranges
        val behind = cluster.awaitLeader(second).let { leader -> cluster.runningNodes.first { it != leader } }.id
        cluster.isolate(setOf(behind))
        val many = (0 until 200).map { Bytes.ofUtf8("b${100 + it}") }
        val few = listOf("a", "d", "e").map(Bytes::ofUtf8)
        (many + few).forEach(::put)

        // Every part holds one entry, so the transfer is still running when its first part arrives.
        cluster.heal()
        val receivedDirectory = checkNotNull(cluster.node(behind)).database.receivedDirectory
        assertTrue(cluster.loop.runUntil(10_000) { receivedDirectory.listDirectoryEntries().isNotEmpty() }, "no transfer started")
        assertEquals(listOf("2-"), receivedDirectory.listDirectoryEntries().map { it.name.take(2) })

        // The other ranges get what they missed from the log and answer reads meanwhile.
        val hasOthers = { listOf(first, last).all { indexOn(behind, it) >= leaderIndex(it) } }
        assertTrue(cluster.loop.runUntil(4_000, hasOthers), "the other ranges did not catch up")
        assertEquals(emptyMap(), cluster.dataTransfers, "the transfer is already over")
        val store = checkNotNull(cluster.node(behind)).store
        for (key in few) assertEquals(value, store.get(key, Consistency.EVENTUAL).getNow(null))

        cluster.crash(behind)
        assertEquals(value, cluster.await(cluster.awaitLeader(second).store.get(many.last())))
        cluster.start(behind)
        val hasAll = { cluster.ranges.all { indexOn(behind, it) >= leaderIndex(it) } }
        assertTrue(cluster.loop.runUntil(30_000, hasAll), "the node did not catch up")

        assertEquals(setOf(second.id), cluster.dataTransfers.keys)
        assertEquals((many + few).sorted().map { Entry(it, value) }, contents(checkNotNull(cluster.node(behind))))
    }

    /** Going on without one range would leave a node that looks healthy and holds back the others. */
    @Test
    fun `a node stops all ranges when one cannot apply an entry`() {
        val range = cluster.ranges[1]
        val leader = cluster.awaitLeader(range)

        // The other ranges write nothing, so they do not notice that they cannot either.
        for (node in cluster.runningNodes) node.database.rocks.dropColumnFamily(node.database.metadata)
        leader.store.put(range.start, value)

        val isDown = { cluster.runningNodes.all { node -> node.replicas.stopped.isDone && cluster.ranges.none { node.replicas[it.id].isRunning } } }
        assertTrue(cluster.loop.runUntil(20_000, isDown), "a range kept running")
        for (node in cluster.runningNodes) assertEquals(emptyList(), contents(node))
    }

    @Test
    fun `sent writes of all ranges become unknown when their leaders lose power`() {
        val leaders = cluster.ranges.associateWith { cluster.awaitLeader(it).id }
        val asked = cluster.runningNodes.minBy { node -> leaders.values.count { it == node.id } }
        val ledElsewhere = leaders.filterValues { it != asked.id }.keys
        assertTrue(ledElsewhere.size > 1)

        cluster.extraDelayMillis = { _, to -> if (to == asked.id) null else 0 }
        val writes = ledElsewhere.map { asked.store.put(it.start, value) }
        cluster.loop.runFor(200)
        assertTrue(writes.none { it.isDone })

        cluster.nodeIds.filter { it != asked.id }.forEach(cluster::crash)
        cluster.loop.runFor(1_000)

        for (write in writes) assertIs<StoreException.OutcomeUnknown>(write.handle { _, failure -> failure }.getNow(null))
    }

    private fun put(key: Bytes) {
        val range = cluster.ranges.single { key in it }
        assertEquals(WriteResult.Applied, cluster.await(cluster.awaitLeader(range).store.put(key, value)))
    }

    /** Any node takes the call. Each range may have another leader. */
    private fun scan(start: Bytes, limit: Int) = cluster.await(cluster.runningNodes.first().store.scan(Scan(start, end = null, limit)))

    private fun indexOn(id: String, range: KeyRange): Long = checkNotNull(cluster.node(id)).replicas[range.id].appliedIndex

    private fun leaderIndex(range: KeyRange): Long = checkNotNull(cluster.lastLeaderOf(range)).replicas[range.id].appliedIndex

    /** Everything on the disk of the node, whichever range it belongs to. */
    private fun contents(node: SimulatedCluster.Node): List<Entry> =
        AppliedState(node.database, KeyRange.ALL).scan(Scan(Bytes.EMPTY, end = null, limit = 1_000)).entries
}
