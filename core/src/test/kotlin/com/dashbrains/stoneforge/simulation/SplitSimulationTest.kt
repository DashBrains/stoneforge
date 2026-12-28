package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Splits at chosen moments. The three nodes start with one range. */
class SplitSimulationTest {

    @TempDir
    lateinit var directory: Path

    private val value = bytes("value")

    @Test
    fun `a split on any node gives both halves a leader and keeps every key`() = withCluster { cluster ->
        val keys = listOf("a", "m", "z").map(::bytes)
        for (key in keys) cluster.put(key)

        for ((node, key) in cluster.runningNodes.zip(listOf("m", "g", "t"))) cluster.await(node.store.split(bytes(key)))
        val ids = cluster.runningNodes.map { it.replicas.ranges.map { range -> range.id } }
        cluster.await(cluster.runningNodes.first().store.split(bytes("m")))
        cluster.loop.runFor(3_000)

        for (node in cluster.runningNodes) {
            assertEquals(listOf("", "g", "m", "t").map(::bytes), node.replicas.ranges.map { it.start })
            assertEquals(ids.last(), node.replicas.ranges.map { it.id }, "the repeated split changed something")
            assertEquals(listOf(value, value, value), cluster.await(node.store.getMany(keys)))
            assertEquals(bytes("g"), cluster.await(node.store.scan(Scan(Bytes.EMPTY, end = null, limit = 10))).nextKey)
            for (key in keys) assertEquals(WriteResult.Applied, cluster.await(node.store.put(key, value)))

            val crossing = node.store.write(Write(keys.map(Mutation::Delete)))
            cluster.loop.runUntil(9_000, crossing::isDone)
            assertEquals(bytes("g"), assertIs<StoreException.CrossesRanges>(crossing.exceptionNow()).splitKey)
        }
    }

    /** The leader has cut the range, and one node learns of it only later. */
    @Test
    fun `calls under way during a split end with an answer, also on a node that is behind`() = withCluster(maxLogBatchBytes = 100_000) { cluster ->
        val keys = listOf("a", "b", "y", "z").map(::bytes)
        for (key in keys) cluster.put(key)
        val leader = cluster.awaitLeader()
        val behind = cluster.runningNodes.first { it != leader }
        cluster.extraDelayMillis = { from, to -> if (from == leader.id && to == behind.id) 400 else 0 }

        val split = leader.store.split(bytes("m"))
        val started = mutableListOf<Pair<String, CompletableFuture<*>>>()
        repeat(40) { round ->
            for (node in cluster.runningNodes) started += callsOn(node.store, keys, round).map { (name, call) -> "$name on ${node.id} in round $round" to call }
            cluster.loop.runFor(25)
        }
        assertTrue(split.isDone, "the split took longer than the calls that should overlap it")
        assertEquals(1, behind.replicas.ranges.size, "no node was behind")
        cluster.loop.runFor(8_500)

        for ((name, call) in started) {
            assertTrue(call.isDone, "$name never ended")
            val failure = if (call.isCompletedExceptionally) call.exceptionNow() else null
            if (name.startsWith("crossing")) {
                assertTrue(failure == null || (failure as? StoreException.CrossesRanges)?.splitKey == bytes("m"), "$name failed with $failure")
            } else {
                assertEquals(null, failure, name)
            }
        }
        assertTrue(started.any { (name, call) -> name.startsWith("crossing") && call.isCompletedExceptionally }, "no write crossed the split")
        assertEquals(listOf(2, 2, 2), cluster.runningNodes.map { it.replicas.ranges.size })
    }

    private fun callsOn(store: KeyValueStore, keys: List<Bytes>, round: Int) = listOf(
        "lower write" to store.put(keys[0], bytes("a$round")),
        "upper write" to store.put(keys[3], bytes("z$round")),
        "crossing write" to store.write(Write(listOf(keys[1], keys[2]).map { Mutation.Put(it, bytes("both$round")) })),
        "strong read" to store.get(keys[3]),
        "best-effort read" to store.get(keys[3], Consistency.BEST_EFFORT),
        "getMany" to store.getMany(keys),
        "scan" to store.scan(Scan(keys[2], end = null, limit = 10)),
        "repeated split" to store.split(bytes("m")),
    )

    @Test
    fun `a node that was offline applies one or two splits from the log, whenever it crashes`() {
        catchUpAfterCrashes(writeCount = 3, listOf(0, 50, 100, 500, 1_000, 1_500, 2_000))
    }

    /** Every part of the data holds one entry, so the transfer takes about half a second. */
    @Test
    fun `a node that was offline fetches both sides of one or two splits, whenever it crashes`() {
        catchUpAfterCrashes(writeCount = 45, listOf(0, 100, 200, 300, 400, 600, 900, 1_500))
    }

    /** Each case is a separate single-threaded simulation, so the cases can share the machine's cores. */
    private fun catchUpAfterCrashes(writeCount: Int, crashMillis: List<Long>) {
        val cases = listOf(listOf("m"), listOf("m", "g"), listOf("m", "t")).flatMap { splitKeys -> crashMillis.map { splitKeys to it } }

        cases.parallelStream().forEach { (splitKeys, millis) -> catchUp(splitKeys, writeCount, millis) }
    }

    /** Splits while one node is offline, then crashes that node [crashMillis] after it is back. */
    private fun catchUp(splitKeys: List<String>, writeCount: Int, crashMillis: Long) = withCluster { cluster ->
        val behind = cluster.awaitLeader().let { leader -> cluster.runningNodes.first { it != leader } }.id
        val keys = listOf("a", "h", "n", "u").map(::bytes)
        for (key in keys + bytes("x")) cluster.put(key)
        cluster.loop.runFor(1_000)
        cluster.isolate(setOf(behind))
        for (splitKey in splitKeys) {
            cluster.await(cluster.awaitLeader().store.split(bytes(splitKey)))
            repeat(writeCount) { cluster.put(keys[it % keys.size], bytes("new$it")) }
        }
        cluster.await(cluster.runningNodes.first { it.id != behind }.store.delete(bytes("x")))
        // A follower can apply an entry after the leader has acknowledged it.
        val haveSameEntries = { cluster.runningNodes.filter { it.id != behind }.map { it.appliedIndexes }.toSet().size == 1 }
        assertTrue(cluster.loop.runUntil(5_000, haveSameEntries), "the follower did not apply the last entries")

        cluster.heal()
        cluster.loop.runFor(crashMillis)
        cluster.crash(behind)
        cluster.start(behind)

        val case = "splits at $splitKeys, a crash after $crashMillis ms"
        val expected = checkNotNull(cluster.runningNodes.first { it.id != behind }).appliedIndexes
        val node = checkNotNull(cluster.node(behind))
        val hasAll = { node.appliedIndexes.keys == expected.keys && expected.all { (range, index) -> node.appliedIndexes.getValue(range) >= index } }
        assertTrue(cluster.loop.runUntil(30_000, hasAll), "$case: the node has ${node.appliedIndexes} instead of $expected")
        assertEquals(writeCount > 20, cluster.missedSplitTransferCount > 0, "$case: the node caught up in another way")
        // ReplicaAgreement compared the data of every range with that of the other nodes.
        assertEquals(contents(cluster.runningNodes.first { it.id != behind }), contents(node), case)
    }

    /**
     * One node has the split only in its log and one fetched the data, when the only node that applied
     * the split is lost. The two others are a majority, so no acknowledged write may be missing.
     */
    @Test
    fun `both halves survive the loss of the only node that applied the split`() = withCluster { cluster ->
        val first = cluster.awaitLeader()
        val (second, third) = cluster.nodeIds - first.id
        val upper = (1..5).map { bytes("u$it") }
        cluster.isolate(setOf(third))
        for (key in upper) cluster.put(key)
        repeat(60) { cluster.put(bytes("a"), bytes("old$it")) }

        val split = first.store.split(bytes("m"))
        assertTrue(cluster.loop.runUntil(5_000) { first.replicas.ranges.size == 2 }, "the split was not applied")
        assertEquals(1, checkNotNull(cluster.node(second)).replicas.ranges.size, "the second node applied the split as well")
        cluster.crash(second)
        cluster.heal()
        val hasFetched = { checkNotNull(cluster.node(third)).replicas.ranges.size == 2 }
        assertTrue(cluster.loop.runUntil(20_000, hasFetched), "the third node did not fetch the data")
        assertTrue(cluster.missedSplitTransferCount > 0, "the third node applied the log")
        cluster.crash(first.id)
        assertTrue(split.isDone)

        cluster.start(second)
        for (key in upper) assertEquals(value, cluster.await(cluster.awaitCall { it.store.get(key) }))
        assertEquals(bytes("old59"), cluster.await(cluster.awaitCall { it.store.get(bytes("a")) }))
        assertEquals(WriteResult.Applied, cluster.await(cluster.awaitCall { it.store.put(bytes("u1"), bytes("new")) }))
    }

    @Test
    fun `an acknowledged split and the first write to the new range survive a power loss of all nodes`() = withCluster { cluster ->
        for (key in listOf("a", "z")) cluster.put(bytes(key))
        cluster.await(cluster.awaitLeader().store.split(bytes("m")))
        cluster.nodeIds.forEach(cluster::crash)
        cluster.nodeIds.forEach(cluster::start)
        cluster.await(cluster.awaitCall { it.store.put(bytes("n"), bytes("first")) })
        cluster.nodeIds.forEach(cluster::crash)
        cluster.nodeIds.forEach(cluster::start)

        val values = listOf("a", "n", "z").map { key -> cluster.await(cluster.awaitCall { it.store.get(bytes(key)) }) }
        assertEquals(listOf(value, bytes("first"), value), values)
        assertEquals(bytes("m"), cluster.await(cluster.awaitCall { it.store.scan(Scan(Bytes.EMPTY, end = null, limit = 10)) }).nextKey)
    }

    @Test
    fun `a node stops all ranges when one that a split added cannot apply an entry`() = withCluster { cluster ->
        cluster.await(cluster.awaitLeader().store.split(bytes("m")))
        assertTrue(cluster.loop.runUntil(5_000) { cluster.runningNodes.all { it.replicas.ranges.size == 2 } })
        cluster.await(cluster.awaitCall { it.store.get(bytes("z")) })

        for (node in cluster.runningNodes) node.database.rocks.dropColumnFamily(node.database.metadata)
        cluster.runningNodes.first().store.put(bytes("z"), value)

        val isDown = { cluster.runningNodes.all { node -> node.replicas.stopped.isDone && node.replicas.ranges.none { node.replicas[it.id].isRunning } } }
        assertTrue(cluster.loop.runUntil(20_000, isDown), "a range kept running")
    }

    /** Repeats a call that found no leader in time. */
    private fun <T> SimulatedCluster.awaitCall(call: (SimulatedCluster.Node) -> CompletableFuture<T>): CompletableFuture<T> {
        repeat(5) {
            val attempt = call(runningNodes.first())
            loop.runUntil(9_000, attempt::isDone)
            if (attempt.isDone && !attempt.isCompletedExceptionally) return attempt
        }

        error("no answer in five attempts")
    }

    private fun SimulatedCluster.put(key: Bytes, newValue: Bytes = value) {
        assertEquals(WriteResult.Applied, await(checkNotNull(lastLeader ?: awaitLeader()).store.put(key, newValue)))
    }

    /** Everything on the disk of the node, whichever range it belongs to. */
    private fun contents(node: SimulatedCluster.Node): List<Entry> = node.replicas.ranges
        .flatMap { range -> node.store.scan(Scan(range.start, end = null, limit = 1_000), Consistency.EVENTUAL).join().entries }

    private fun withCluster(maxLogBatchBytes: Int = 100, test: (SimulatedCluster) -> Unit) =
        SimulatedCluster(seed = 1, Files.createTempDirectory(directory, "cluster"), maxLogBatchBytes = maxLogBatchBytes).use(test)

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
