package com.dashbrains.stoneforge.benchmark

import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import java.time.Duration
import java.util.SplittableRandom
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

private const val FILL_BATCH = 1_000

/** Well below the largest write that a store accepts. */
private const val FILL_BATCH_BYTES = 1024 * 1024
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
        val batchSize = (FILL_BATCH_BYTES / data.valueBytes).coerceIn(1, FILL_BATCH)
        val batches = (0 until data.keyCount).chunked(batchSize)

        onClients(FILL_CLIENTS) { client ->
            val random = SplittableRandom(client.toLong())
            for (batch in batches.indices.filter { it % FILL_CLIENTS == client }) {
                write(stores[client % stores.size], batches[batch].map { data.put(it, random) })
            }
        }
    }

    /** Cuts the write wherever a range ends, because the tool does not know the ranges of the cluster. */
    private fun write(store: KeyValueStore, puts: List<Mutation.Put>) {
        try {
            store.write(Write(puts)).get()
        } catch (failure: ExecutionException) {
            val splitKey = (failure.cause as? StoreException.CrossesRanges)?.splitKey ?: throw failure

            puts.partition { it.key < splitKey }.toList().forEach { write(store, it) }
        }
    }

    fun run(workload: Workload, clients: Int): LoadResult {
        val from = System.nanoTime() + warmup.toNanos()
        val until = from + duration.toNanos()

        val samples = onClients(clients) { client -> measure(workload, stores[client % stores.size], SplittableRandom(client.toLong()), from, until) }

        return LoadResult(samples, duration)
    }

    /**
     * Only calls that end between [from] and [until] count for the speed. The call that still runs at
     * [until] counts for the latencies and failures. A store that stops answering would hide otherwise.
     */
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

            if (end - from >= 0) samples.add(end - start, succeeded, isInTime = end - until < 0)
            if (end - until >= 0) return samples
        }
    }

    private fun <T> onClients(count: Int, task: (client: Int) -> T): List<T> =
        Executors.newVirtualThreadPerTaskExecutor().use { threads ->
            List(count) { client -> threads.submit<T> { task(client) } }.map(Future<T>::get)
        }
}
