package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals

/** Splits the ranges of one node without others, with real threads. */
class SplitReplicasTest {

    @TempDir
    lateinit var directory: Path

    private val identity = NodeIdentity("n1", setOf("n1"), splitKeys = emptyList())
    private val keys = (0..99).map { bytes("%02d".format(it)) }

    @Test
    fun `clients see their own writes while the range is split many times`() {
        val lastWritten = ConcurrentHashMap<Bytes, Bytes>()
        val data = directory.resolve("data")

        runSingleNode(identity, data) { _, replicas ->
            val isStopping = AtomicBoolean()

            Executors.newVirtualThreadPerTaskExecutor().use { threads ->
                val clients = keys.map { key ->
                    threads.submit {
                        var number = 0
                        while (!isStopping.get()) {
                            val value = bytes("${number++}")
                            assertEquals(WriteResult.Applied, replicas.store.put(key, value).get(20, TimeUnit.SECONDS))
                            lastWritten[key] = value
                            assertEquals(value, replicas.store.get(key).get(20, TimeUnit.SECONDS))
                        }
                    }
                }
                val splitters = keys.drop(1).shuffled().chunked(33).map { chunk ->
                    threads.submit { for (key in chunk) replicas.store.split(key).get(20, TimeUnit.SECONDS) }
                }
                try {
                    splitters.forEach { it.get(60, TimeUnit.SECONDS) }
                } finally {
                    isStopping.set(true)
                }
                clients.forEach { it.get(40, TimeUnit.SECONDS) }
            }
            assertEquals(listOf(Bytes.EMPTY) + keys.drop(1), replicas.ranges.map { it.start })
        }

        runSingleNode(identity, data) { _, replicas ->
            assertEquals(keys.size, replicas.ranges.size)
            assertEquals(lastWritten.toMap(), keys.associateWith { replicas.store.get(it).get(20, TimeUnit.SECONDS) })
        }
    }

    /** Nothing else syncs after the answer, so a later sync cannot hide that one came too early. */
    @Test
    fun `an acknowledged split and the first write after it survive a power loss right after their answers`() {
        val original = directory.resolve("original")
        val afterSplit = directory.resolve("afterSplit")
        val afterWrite = directory.resolve("afterWrite")

        runSingleNode(identity, original) { database, replicas ->
            replicas.store.put(keys[7], bytes("old")).get(10, TimeUnit.SECONDS)
            replicas.store.split(keys[5]).get(10, TimeUnit.SECONDS)
            database.copyAfterPowerLoss(original, afterSplit)

            replicas.store.put(keys[8], bytes("new")).get(10, TimeUnit.SECONDS)
            database.copyAfterPowerLoss(original, afterWrite)
        }

        for ((copy, newest) in listOf(afterSplit to null, afterWrite to bytes("new"))) {
            runSingleNode(identity, copy) { _, replicas ->
                assertEquals(listOf(bytes("old"), newest), listOf(keys[7], keys[8]).map { replicas.store.get(it).get(10, TimeUnit.SECONDS) })
                // The split is in the log, but a node applies the end of its log again only once it leads.
                replicas.store.get(Bytes.EMPTY).get(10, TimeUnit.SECONDS)
                assertEquals(listOf(Bytes.EMPTY, keys[5]), replicas.ranges.map { it.start })
            }
        }
    }

    @Test
    fun `a stop during splits stops the new ranges as well`() {
        repeat(8) { round ->
            val data = directory.resolve("data$round")

            runSingleNode(identity, data) { _, replicas ->
                val splits = keys.drop(1).map { replicas.store.split(it) }
                splits[round].get(10, TimeUnit.SECONDS)

                replicas.stop().get(10, TimeUnit.SECONDS)
                replicas.stopped.get(10, TimeUnit.SECONDS)

                assertEquals(emptyList(), replicas.ranges.filter { replicas[it.id].isRunning })
                for (split in splits) split.handle { _, _ -> }.get(10, TimeUnit.SECONDS)
            }
            // The list of ranges on the disk is whole, or the node would refuse to start.
            runSingleNode(identity, data) { _, replicas -> assertEquals(null, replicas.store.get(keys[1]).get(10, TimeUnit.SECONDS)) }
        }
    }

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
