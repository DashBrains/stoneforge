package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyGrouping
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AutomaticSplitTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `keeps grouped writes together through repeated splits and power loss`() {
        val settings = AutoSplit(150, KeyGrouping.DelimitedPrefix(Bytes.ofUtf8("|")))
        SimulatedCluster(17, directory, autoSplit = settings).use { cluster ->
            val leader = cluster.awaitLeader()
            val behind = cluster.runningNodes.first { it != leader }.id
            cluster.crash(behind)
            val value = Bytes.of(ByteArray(40) { 7 })
            val writes = ('a'..'h').map { prefix ->
                Write(listOf("first", "second").map { Bytes.ofUtf8("$prefix|$it") }.map { Mutation.Put(it, value) })
            }

            for (write in writes) {
                assertEquals(WriteResult.Applied, cluster.await(leader.store.write(write)))
            }
            assertTrue(cluster.loop.runUntil(30_000) { cluster.runningNodes.all { it.replicas.ranges.size == writes.size } })

            cluster.start(behind)
            val allCaughtUp = {
                val target = cluster.runningNodes.first { it.id != behind }.replicas.ranges
                cluster.runningNodes.size == 3 && cluster.runningNodes.all { it.replicas.ranges == target && target.size == writes.size }
            }
            assertTrue(cluster.loop.runUntil(30_000, allCaughtUp))
            cluster.nodeIds.forEach(cluster::crash)
            cluster.nodeIds.forEach(cluster::start)
            assertTrue(cluster.loop.runUntil(30_000, allCaughtUp))

            val starts = listOf(Bytes.EMPTY) + ('b'..'h').map { Bytes.ofUtf8("$it|") }
            for (node in cluster.runningNodes) {
                assertEquals(starts, node.replicas.ranges.map { it.start })
                for (write in writes) {
                    assertEquals(listOf(value, value), cluster.await(node.store.getMany(write.mutations.map(Mutation::key))))
                    assertEquals(WriteResult.Applied, cluster.await(node.store.write(write)))
                }
            }
            assertEquals(7, cluster.upkeep.automaticSplits.count { it.end != null })
        }
    }
}
