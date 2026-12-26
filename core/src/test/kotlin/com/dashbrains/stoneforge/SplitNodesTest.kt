package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.localAddresses
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Splits ranges of three nodes with real threads, clocks and network connections in one process. */
class SplitNodesTest {

    @TempDir
    lateinit var directory: Path

    private val ids = listOf("n1", "n2", "n3")
    private val members = localAddresses(ids)
    private val running = ConcurrentHashMap<String, StoneforgeNode>()
    private val keys = (0..39).map { bytes("%02d".format(it)) }

    @AfterTest
    fun close() = running.values.forEach(StoneforgeNode::close)

    /** One node closes in the middle, comes back, and has to end up with the same ranges. */
    @Test
    fun `clients see their own writes while nodes split a range, close and come back`() {
        ids.forEach(::start)
        val lastWritten = ConcurrentHashMap<Bytes, Bytes>()
        val isStopping = AtomicBoolean()

        Executors.newVirtualThreadPerTaskExecutor().use { threads ->
            val clients = keys.map { key ->
                threads.submit {
                    var number = 0
                    while (!isStopping.get()) {
                        val value = bytes("${number++}")
                        // With the condition, a repeated write cannot undo a later one, however late it arrives.
                        val write = Write(listOf(Mutation.Put(key, value)), listOf(Condition(key, lastWritten[key])))
                        untilAnswered { it.write(write) }
                        lastWritten[key] = value
                        assertEquals(value, untilAnswered { it.get(key) })
                    }
                }
            }
            try {
                val splits = keys.drop(1).shuffled()
                for (key in splits.take(13)) untilAnswered { it.split(key) }
                val during = splits.drop(13).take(13).map { key -> threads.submit { untilAnswered { it.split(key) } } }
                checkNotNull(running.remove("n2")).close()
                during.forEach { it.get(60, TimeUnit.SECONDS) }
                start("n2")
                for (key in splits.drop(26)) untilAnswered { it.split(key) }
            } finally {
                isStopping.set(true)
            }
            clients.forEach { it.get(60, TimeUnit.SECONDS) }
        }

        // Only n2 and n3 are left, so an answer proves that n2 has every range and all of its data.
        checkNotNull(running.remove("n1")).close()
        assertEquals(lastWritten.toMap(), keys.associateWith { key -> untilAnswered { it.get(key) } })
        for (key in keys.dropLast(1)) assertEquals(keys[keys.indexOf(key) + 1], untilAnswered { it.scan(Scan(key, end = null, limit = 5)) }.nextKey)
    }

    /** Asks every node until one of them answers. Repeat only calls that change nothing the second time. */
    private fun <T> untilAnswered(call: (KeyValueStore) -> CompletableFuture<T>): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(50)
        var last: Throwable? = null

        while (System.nanoTime() < deadline) {
            for (node in running.values.shuffled()) {
                try {
                    return call(node).get(20, TimeUnit.SECONDS)
                } catch (failure: ExecutionException) {
                    assertTrue(failure.cause is StoreException, "unexpected failure ${failure.cause}")
                    last = failure
                }
            }
            Thread.sleep(20)
        }

        throw AssertionError("no node answered within 50 seconds", last)
    }

    private fun start(id: String) {
        running[id] = StoneforgeNode.start(NodeOptions(id, members, directory.resolve(id)))
    }

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
