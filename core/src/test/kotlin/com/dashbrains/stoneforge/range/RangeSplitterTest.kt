package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeIdentity
import io.microraft.executor.RaftNodeExecutor
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.RocksDBException
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/** The replicas run on real threads. The splitter runs on the thread of the test with a virtual clock. */
class RangeSplitterTest {

    @TempDir
    lateinit var directory: Path

    private val loop = EventLoop()
    private val start = loop.nowMillis
    private val searches = mutableListOf<Search>()
    private val splits = mutableListOf<Bytes>()
    private var choice: (KeyRange) -> SplitChoice? = { SplitChoice.BelowLimit }
    private var splitAnswer = CompletableFuture<Unit>()

    @Test
    fun `waits longer after each search without a split, and until the range has changed`() = runSplitter { replicas ->
        loop.runFor(7_200_000)
        assertEquals(listOf(1L), searches.map { it.second })

        // The pauses are 30 seconds, then 60, and so on. The range changes every 10 seconds from now on.
        searches.clear()
        val changesFrom = seconds()
        while (seconds() < changesFrom + 8_000) {
            replicas.change()
            loop.runFor(10_000)
        }
        val gaps = searches.map { it.second }.zipWithNext { earlier, later -> later - earlier }
        assertEquals(listOf(60L, 120L, 240L, 480L, 960L, 1_920L, 3_600L), gaps)
    }

    @Test
    fun `reads a range again after a failure, although the range has not changed`() = runSplitter {
        choice = { throw RocksDBException("expected in this test") }
        loop.runFor(31_000)

        assertEquals(listOf(1L, 31L), searches.map { it.second })
    }

    @Test
    fun `searches again at once after a split by a caller`() = runSplitter { replicas ->
        loop.runFor(5_000)
        val added = Bytes.ofUtf8("m")
        replicas.store.split(added).get(10, TimeUnit.SECONDS)
        // The new range elects its leader on a real thread. It takes part in the next check only once it has one.
        replicas.store.get(added).get(10, TimeUnit.SECONDS)
        loop.runFor(2_000)

        assertEquals(listOf(Bytes.EMPTY to 1L, added to 6L, Bytes.EMPTY to 7L), searches.map { it.start to it.second })
    }

    @Test
    fun `gives every range its turn and waits for one split before the next search`() = runSplitter("b", "c") {
        choice = { range -> if (range.start == Bytes.ofUtf8("b")) SplitChoice.At(Bytes.ofUtf8("bb")) else SplitChoice.BelowLimit }
        loop.runFor(10_000)
        assertEquals(listOf(Bytes.EMPTY, Bytes.ofUtf8("b")), searches.map { it.start })
        assertEquals(listOf(Bytes.ofUtf8("bb")), splits)

        splitAnswer.complete(Unit)
        loop.runFor(1_000)
        assertEquals(Bytes.ofUtf8("c"), searches.last().start)
    }

    @Test
    fun `drops a place that it found in a range which has changed meanwhile`() = runSplitter { replicas ->
        choice = {
            replicas.store.split(Bytes.ofUtf8("m")).get(10, TimeUnit.SECONDS)
            SplitChoice.At(Bytes.ofUtf8("c"))
        }
        loop.runFor(1_000)

        assertEquals(1, searches.size)
        assertEquals(emptyList(), splits)
    }

    private fun runSplitter(vararg splitKeys: String, test: (NodeReplicas) -> Unit) =
        runSingleNode(NodeIdentity("n1", setOf("n1"), splitKeys.map(Bytes::ofUtf8)), directory) { _, replicas ->
            // A strong read of each range needs its leader.
            replicas.ranges.forEach { replicas.store.get(it.start).get(10, TimeUnit.SECONDS) }

            RangeSplitter(
                maxRangeBytes = 100,
                replicas = replicas,
                executor = executor,
                clock = loop.clock,
                estimate = { 101 },
                findSplit = { range, _ ->
                    searches += Search(range.start, seconds())
                    choice(range)
                },
                split = { _, key ->
                    splits += key
                    splitAnswer
                },
            ).start()
            test(replicas)
        }

    private fun NodeReplicas.change() = assertEquals(WriteResult.Applied, store.put(Bytes.EMPTY, Bytes.EMPTY).get(10, TimeUnit.SECONDS))

    private fun seconds(): Long = (loop.nowMillis - start) / 1_000

    private class Search(val start: Bytes, val second: Long)

    private val executor = object : RaftNodeExecutor {
        override fun execute(task: Runnable) = loop.after(0, task::run)
        override fun submit(task: Runnable) = execute(task)
        override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
    }
}
