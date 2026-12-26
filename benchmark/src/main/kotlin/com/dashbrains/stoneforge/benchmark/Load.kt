package com.dashbrains.stoneforge.benchmark

import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import java.time.Duration
import java.util.SplittableRandom
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

private const val FILL_BATCH = 1_000
private const val FILL_CLIENTS = 4

/**
 * Sends calls from many clients at once. A client sends its next call when the last one is answered,
 * so a slow store also gets fewer calls. The latencies are those of a store at full load.
 */
internal class Load(
    private val stores: List<KeyValueStore>,
    private val data: DataShape,
    private val warmup: Duration,
    private val duration: Duration,
) {

    /** Writes every key once, so that reads find something. */
    fun fill() {
        val batches = (0 until data.keyCount).chunked(FILL_BATCH)

        onClients(FILL_CLIENTS) { client ->
            val random = SplittableRandom(client.toLong())
            for (batch in batches.indices.filter { it % FILL_CLIENTS == client }) {
                stores[client % stores.size].write(Write(batches[batch].map { data.put(it, random) })).get()
            }
        }
    }

    fun run(workload: Workload, clients: Int): LoadResult {
        val from = System.nanoTime() + warmup.toNanos()
        val until = from + duration.toNanos()

        val samples = onClients(clients) { client -> measure(workload, stores[client % stores.size], SplittableRandom(client.toLong()), from, until) }

        return LoadResult(samples, duration)
    }

    /** Counts the calls that end between [from] and [until]. */
    private fun measure(workload: Workload, store: KeyValueStore, random: SplittableRandom, from: Long, until: Long): Samples {
        val samples = Samples()

        while (true) {
            val start = System.nanoTime()
            val succeeded = try {
                workload.call(store, data, random).get()
                true
            } catch (failure: ExecutionException) {
                if (failure.cause !is StoreException) throw failure
                false
            }
            val end = System.nanoTime()

            if (end - until >= 0) return samples
            if (end - from >= 0) samples.add(end - start, succeeded)
        }
    }

    private fun <T> onClients(count: Int, task: (client: Int) -> T): List<T> =
        Executors.newVirtualThreadPerTaskExecutor().use { threads ->
            List(count) { client -> threads.submit<T> { task(client) } }.map(Future<T>::get)
        }
}
