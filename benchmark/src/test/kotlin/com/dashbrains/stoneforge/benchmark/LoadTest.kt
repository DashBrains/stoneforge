package com.dashbrains.stoneforge.benchmark

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LoadTest {

    private val data = DataShape(keyCount = 2_500, valueBytes = 16, batchSize = 10, scanLimit = 10)

    @Test
    fun `fills every key`() {
        val store = MemoryStore()

        load(store).fill()

        assertEquals((0 until 2_500).map(data::key).toSet(), store.values.keys.toSet())
    }

    @Test
    fun `fills every key of a store with several ranges`() {
        val store = MemoryStore(splitKeys = listOf(700, 1_300, 1_301).map(data::key))

        load(store).fill()

        assertEquals((0 until 2_500).map(data::key).toSet(), store.values.keys.toSet())
    }

    @Test
    fun `measures how long and how many calls the store takes`() {
        val store = MemoryStore(delayMillis = 20)

        val result = load(store).run(Workload.READ_EVENTUAL, clients = 4)

        // Four clients that wait 20 ms for every answer make at most 200 calls a second.
        assertTrue(result.callsPerSecond in 40.0..200.0, "${result.callsPerSecond} calls a second")
        assertTrue(result.latencyMillis(0.5) >= 20)
        assertTrue(result.latencyMillis(1.0) >= result.latencyMillis(0.5))
        assertEquals(0, result.failed)
        assertEquals(setOf(Consistency.EVENTUAL), store.consistencies)
    }

    @Test
    fun `counts failed calls apart from the others`() {
        val result = load(MemoryStore(delayMillis = 5, isFailing = true)).run(Workload.WRITE, clients = 2)

        assertEquals(0.0, result.callsPerSecond)
        assertTrue(result.failed > 0)
    }

    @Test
    fun `shows calls that end after the measurement`() {
        val slow = load(MemoryStore(delayMillis = 900)).run(Workload.WRITE, clients = 2)
        val failing = load(MemoryStore(delayMillis = 900, isFailing = true)).run(Workload.WRITE, clients = 2)

        assertEquals(0.0, slow.callsPerSecond)
        assertTrue(slow.latencyMillis(1.0) >= 900)
        assertEquals(2, failing.failed)
    }

    @Test
    fun `fills large values in writes that a store accepts`() {
        val store = MemoryStore()

        Load(listOf(store), data.copy(keyCount = 1_000, valueBytes = 8 * 1024), Duration.ZERO, Duration.ZERO).fill()

        assertEquals(1_000, store.values.size)
        assertTrue(store.largestWrite.get() <= 1024 * 1024, "${store.largestWrite} bytes")
    }

    @Test
    fun `takes latencies from the sorted calls`() {
        val samples = List(2) { client ->
            Samples().apply { for (millis in 1L..5_000L) add(TimeUnit.MILLISECONDS.toNanos(if (client == 0) millis else 10_001 - millis), succeeded = true, isInTime = true) }
        }
        val result = LoadResult(samples, Duration.ofSeconds(10))

        assertEquals(1_000.0, result.callsPerSecond)
        assertEquals(listOf(5_000.0, 9_900.0, 10_000.0), listOf(0.5, 0.99, 1.0).map(result::latencyMillis))
    }

    @Test
    fun `refuses options it does not know`() {
        assertFailsWith<IllegalArgumentException> { BenchmarkOptions.parse(listOf("client=5")) }
        assertFailsWith<IllegalArgumentException> { BenchmarkOptions.parse(listOf("workloads=fast")) }
        assertFailsWith<IllegalArgumentException> { BenchmarkOptions.parse(listOf("clients=0")) }
    }

    private fun load(store: KeyValueStore) = Load(listOf(store), data, warmup = Duration.ofMillis(100), duration = Duration.ofMillis(500))

    private class MemoryStore(private val delayMillis: Long = 0, private val isFailing: Boolean = false, private val splitKeys: List<Bytes> = emptyList()) : KeyValueStore {
        val values = ConcurrentHashMap<Bytes, Bytes>()
        val largestWrite = AtomicInteger()
        val consistencies: MutableSet<Consistency> = ConcurrentHashMap.newKeySet()

        override fun get(key: Bytes, consistency: Consistency): CompletableFuture<Bytes?> {
            consistencies += consistency
            return answer { values[key] }
        }

        override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> = answer { keys.map(values::get) }

        override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> = answer { ScanPage(emptyList(), null) }

        override fun write(write: Write): CompletableFuture<WriteResult> = answer {
            val keys = write.mutations.map { it.key }
            splitKeys.firstOrNull { keys.min() < it && it <= keys.max() }?.let { throw StoreException.CrossesRanges(it) }

            largestWrite.accumulateAndGet(write.mutations.sumOf { (it as Mutation.Put).value.size }, ::maxOf)
            for (mutation in write.mutations) values[mutation.key] = (mutation as Mutation.Put).value
            WriteResult.Applied
        }

        override fun split(key: Bytes): CompletableFuture<Unit> = error("the load splits nothing")

        private fun <T> answer(value: () -> T): CompletableFuture<T> {
            val later = CompletableFuture.delayedExecutor(delayMillis, TimeUnit.MILLISECONDS)

            return CompletableFuture.supplyAsync({ if (isFailing) throw StoreException.Unavailable() else value() }, later)
        }
    }
}
