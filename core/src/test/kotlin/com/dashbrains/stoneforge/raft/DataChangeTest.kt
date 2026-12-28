package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeRecords
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import io.microraft.RaftConfig
import io.microraft.executor.RaftNodeExecutor
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/** Whoever follows the data of a replica has to hear of every change, also of one just before a crash. */
class DataChangeTest {

    @TempDir
    lateinit var directory: Path

    private val loop = EventLoop()
    private val node = ClusterNode("n1", address = null, instanceId = 5)

    @Test
    fun `a replica reports the data that a crash left behind when it opens`() {
        val original = directory.resolve("original")
        val copy = directory.resolve("copy")

        NodeDatabase.open(original).use { database ->
            NodeIdentity("n1", setOf("n1"), splitKeys = emptyList()).claim(database)
            assertEquals(emptyList(), listsAfterOpening(database).filter { it.nodes.isNotEmpty() })

            // The power fails after the data is on the disk and before anyone hears of it.
            AppliedState(database, KeyRange.CLUSTER).apply(1, NodeRecords.replace(null, node))
            database.sync()
            database.copyAfterPowerLoss(original, copy)
        }

        NodeDatabase.open(copy).use { database ->
            assertEquals(listOf(NodeList(1, mapOf("n1" to node))), listsAfterOpening(database))
        }
    }

    private fun listsAfterOpening(database: NodeDatabase): List<NodeList> {
        val executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = loop.after(0, task::run)
            override fun submit(task: Runnable) = loop.after(0, task::run)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
        }
        val raft = RaftConfig.newBuilder().setTransferSnapshotsFromFollowersEnabled(false).build()
        val lists = mutableListOf<NodeList>()

        Replica.open(
            ReplicaConfig("n1", setOf("n1"), KeyRange.CLUSTER, raft), database, ReplicaRuntime(executor, { _, _ -> null }, loop.clock, Random(1)),
            onDataChanged = { state -> lists += NodeRecords.read(state) },
        )

        return lists
    }
}
