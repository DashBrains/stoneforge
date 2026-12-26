package com.dashbrains.stoneforge.benchmark

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.Write
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.random.RandomGenerator

/** What the store holds and how much one call touches. Keys have 8 bytes. */
internal data class DataShape(val keyCount: Int, val valueBytes: Int, val batchSize: Int, val scanLimit: Int) {

    fun key(index: Int): Bytes = Bytes.of(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(index.toLong()).array())

    /** Random bytes, so that compression does not make the data smaller. */
    fun put(index: Int, random: RandomGenerator) = Mutation.Put(key(index), Bytes.of(ByteArray(valueBytes).also(random::nextBytes)))
}

/** One kind of call on random keys. */
internal enum class Workload(val label: String) {
    WRITE("write"),
    WRITE_BATCH("write-batch"),
    READ_STRONG("read-strong"),
    READ_BEST_EFFORT("read-best-effort"),
    READ_EVENTUAL("read-eventual"),
    SCAN_STRONG("scan-strong"),
    ;

    fun call(store: KeyValueStore, data: DataShape, random: RandomGenerator): CompletableFuture<*> {
        val index = random.nextInt(data.keyCount)

        return when (this) {
            WRITE -> store.write(Write(listOf(data.put(index, random))))
            WRITE_BATCH -> store.write(Write(List(data.batchSize) { data.put(random.nextInt(data.keyCount), random) }))
            READ_STRONG -> store.get(data.key(index), Consistency.STRONG)
            READ_BEST_EFFORT -> store.get(data.key(index), Consistency.BEST_EFFORT)
            READ_EVENTUAL -> store.get(data.key(index), Consistency.EVENTUAL)
            SCAN_STRONG -> store.scan(Scan(data.key(index), end = null, data.scanLimit), Consistency.STRONG)
        }
    }
}
