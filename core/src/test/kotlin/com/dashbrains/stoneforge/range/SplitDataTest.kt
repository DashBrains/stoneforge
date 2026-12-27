package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyGrouping
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.WriteBatch
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SplitDataTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `estimates memtable data including the greatest key and checks only live bytes`() {
        NodeDatabase.open(directory).use { database ->
            val range = KeyRange.ALL
            val data = SplitData(database)
            val settings = AutoSplit(110)
            val high = byteArrayOf(-1, -1)
            WriteBatch().use { batch ->
                batch.put(database.userData, byteArrayOf(), ByteArray(50))
                batch.put(database.userData, high, ByteArray(100))
                database.write(batch)
            }

            assertTrue(data.estimate(range) > settings.maxRangeBytes)
            assertEquals(SplitChoice.At(Bytes.of(high)), data.findSplit(range, settings) { true })

            WriteBatch().use { batch ->
                batch.put(database.userData, byteArrayOf(), ByteArray(5))
                database.write(batch)
            }
            assertTrue(data.estimate(range) > settings.maxRangeBytes, "the estimate still counts the replaced value")
            assertEquals(SplitChoice.BelowLimit, data.findSplit(range, settings) { true })

            WriteBatch().use { batch ->
                batch.delete(database.userData, byteArrayOf())
                database.write(batch)
            }
            assertTrue(data.estimate(range) > settings.maxRangeBytes, "the estimate still counts the deleted key")
            assertEquals(SplitChoice.BelowLimit, data.findSplit(range, settings) { true }, "one group can be small")
        }
    }

    @Test
    fun `reads a large group only until it exceeds the limit`() {
        NodeDatabase.open(directory).use { database ->
            repeat(3) { number ->
                WriteBatch().use { batch ->
                    batch.put(database.userData, byteArrayOf(7, number.toByte()), ByteArray(1024 * 1024))
                    database.write(batch)
                }
            }
            var steps = 0

            val choice = SplitData(database).findSplit(KeyRange.ALL, AutoSplit(1_000, KeyGrouping.FixedPrefix(1))) { ++steps > 0 }

            assertEquals(SplitChoice.NoPlace, choice)
            assertEquals(1, steps)
        }
    }

    @Test
    fun `the node waits for an automatic split search when it closes`() {
        val executors = RangeExecutors("n1")
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stopped = CompletableFuture<Unit>()
        val search = CompletableFuture<SplitChoice?>()

        Executors.newVirtualThreadPerTaskExecutor().use { threads ->
            val closing = threads.submit {
                runSingleNode(NodeIdentity("n1", setOf("n1"), emptyList()), directory, executors) { database, replicas ->
                    replicas.stopped.thenRun { stopped.complete(Unit) }
                    val write = Write(listOf(
                        Mutation.Put(Bytes.EMPTY, Bytes.of(ByteArray(1024 * 1024))),
                        Mutation.Put(Bytes.ofUtf8("last"), Bytes.EMPTY),
                    ))
                    assertEquals(WriteResult.Applied, replicas.store.write(write).get(10, SECONDS))

                    executors.forUpkeep().execute {
                        try {
                            var steps = 0
                            search.complete(SplitData(database).findSplit(KeyRange.ALL, AutoSplit(1)) {
                                if (++steps == 2) {
                                    // The first step has finished, and the search still needs the database.
                                    reading.countDown()
                                    check(release.await(10, SECONDS))
                                }
                                !replicas.isStopping
                            })
                        } catch (failure: Throwable) {
                            search.completeExceptionally(failure)
                        }
                    }
                    assertTrue(reading.await(10, SECONDS), "the search did not reach its second step")
                }
            }

            try {
                stopped.get(10, SECONDS)
                assertFalse(closing.isDone)
                assertFalse(search.isDone)
            } finally {
                release.countDown()
            }
            closing.get(10, SECONDS)
            assertNull(search.get(10, SECONDS))
        }
    }
}
