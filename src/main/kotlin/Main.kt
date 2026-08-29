package com.dashbrains

import org.rocksdb.Options
import org.rocksdb.RocksDB
import org.rocksdb.TransactionDB
import org.rocksdb.TransactionDBOptions
import org.rocksdb.WriteOptions
import java.nio.file.Paths
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.LongAdder

fun main() {
    RocksDB.loadLibrary()

    val options = Options().setCreateIfMissing(true)
    val dbPath =
        Paths
            .get("")
            .toAbsolutePath()
            .resolve("data")
            .toString()
    val db = TransactionDB.open(options, TransactionDBOptions(), dbPath)

    val writerThreads = Runtime.getRuntime().availableProcessors()
    val readerThreads = Runtime.getRuntime().availableProcessors() //* 2

    val writeSeconds = 10
    val readSeconds = 10

    // ---- WRITE PHASE ----
    val writeOps = LongAdder()
    val perThreadKeys = Array(writerThreads) { ArrayList<ByteArray>(200_000) }
    val writeOpts = WriteOptions().setSync(true)

    val writeElapsed =
        runTimedPhase(
            seconds = writeSeconds,
            threads = writerThreads,
        ) { tid, endNs ->
            val localKeys = perThreadKeys[tid]
            while (System.nanoTime() < endNs) {
                val k = randomKey16()
                val v = randomValue100()
                db.put(writeOpts, k, v)
                localKeys.add(k)
                writeOps.increment()
            }
        }

    // Merge keys for read phase
    val totalKeys = perThreadKeys.sumOf { it.size }
    val keys = ArrayList<ByteArray>(totalKeys)
    for (list in perThreadKeys) keys.addAll(list)

    println("=== WRITE ONLY ($writerThreads threads) ===")
    println("Elapsed: %.2f s".format(writeElapsed))
    val w = writeOps.sum()
    println("Writes: $w (${(w / writeElapsed).toLong()} ops/sec)")
    println("Keys stored for reads: ${keys.size}")

    if (keys.isEmpty()) {
        println("No keys written; skipping read phase.")
        db.close()
        options.close()
        return
    }

    // ---- READ PHASE ----
    val readOps = LongAdder()
    val readMiss = LongAdder()

    db.compactRange()

    val readElapsed =
        runTimedPhase(
            seconds = readSeconds,
            threads = readerThreads,
        ) { _, endNs ->
            val rnd = ThreadLocalRandom.current()
            val size = keys.size
            val readDb = RocksDB.openReadOnly(options, dbPath)
            while (System.nanoTime() < endNs) {
                val k = keys[rnd.nextInt(size)]
                val v = readDb.get(k)
                if (v == null) readMiss.increment()
                readOps.increment()
            }
        }

    println("\n=== READ ONLY ($readerThreads threads) ===")
    println("Elapsed: %.2f s".format(readElapsed))
    val r = readOps.sum()
    println("Reads: $r (${(r / readElapsed).toLong()} ops/sec)")
    println("Read misses (should be ~0): ${readMiss.sum()}")

    db.close()
    options.close()
}

private fun runTimedPhase(
    seconds: Int,
    threads: Int,
    worker: (tid: Int, endNs: Long) -> Unit,
): Double {
    val durationNs = seconds * 1_000_000_000L
    val startNs = System.nanoTime()
    val endNs = startNs + durationNs

    val startGate = CountDownLatch(1)
    val doneGate = CountDownLatch(threads)

    val pool = Executors.newFixedThreadPool(threads)
    repeat(threads) { tid ->
        pool.submit {
            try {
                startGate.await()
                worker(tid, endNs)
            } finally {
                doneGate.countDown()
            }
        }
    }

    // start them together
    startGate.countDown()
    doneGate.await()
    pool.shutdown()
    pool.awaitTermination(30, TimeUnit.SECONDS)

    return (System.nanoTime() - startNs).toDouble() / 1_000_000_000.0
}

private fun randomKey16(): ByteArray = ByteArray(16).also { ThreadLocalRandom.current().nextBytes(it) }

private fun randomValue100(): ByteArray = ByteArray(100).also { ThreadLocalRandom.current().nextBytes(it) }
