package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.localAddresses
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Makes many calls at once on every node, so that their messages share the connections between the nodes. */
class GroupedWritesTest {

    @TempDir
    lateinit var directory: Path

    private val ids = listOf("n1", "n2", "n3")
    private val members = localAddresses(ids)
    private val splitKeys = listOf(Bytes.ofUtf8("m"))
    private var running = emptyList<StoneforgeNode>()

    @AfterTest
    fun close() = running.forEach(StoneforgeNode::close)

    @Test
    fun `each write gets its own answer whatever becomes of the others`() {
        start("first")
        val nodes = running
        val (low, high, missing) = listOf("a", "z", "b").map(Bytes::ofUtf8)
        eventually { nodes[0].put(low, Bytes.EMPTY) }
        eventually { nodes[0].put(high, Bytes.EMPTY) }

        val calls = List(600) { number ->
            val key = Bytes.ofUtf8("${if (number % 2 == 0) "a" else "z"}$number")
            val put = Mutation.Put(key, Bytes.ofUtf8("$number"))
            val write = when (number % 5) {
                0 -> Write(listOf(put), listOf(Condition(if (number % 2 == 0) missing else high, Bytes.ofUtf8("other"))))
                1 -> Write(listOf(Mutation.Put(low, Bytes.EMPTY), Mutation.Put(high, Bytes.EMPTY)))
                else -> Write(listOf(put))
            }
            key to nodes[number % 3].write(write).handle { result, failure -> result ?: failure }
        }

        for ((number, call) in calls.withIndex()) {
            val (key, answer) = call
            val outcome = answer.get(20, TimeUnit.SECONDS)
            val stored = nodes[(number + 1) % 3].get(key).get(20, TimeUnit.SECONDS)

            when (number % 5) {
                0 -> assertEquals(WriteResult.ConditionFailed(if (number % 2 == 0) missing else high), outcome)
                1 -> assertIs<StoreException.CrossesRanges>(outcome)
                else -> assertEquals(WriteResult.Applied, outcome)
            }
            assertEquals(if (number % 5 > 1) Bytes.ofUtf8("$number") else null, stored, "write $number")
        }
    }

    /** All nodes lose power within moments. What was acknowledged before the first one did is on two disks. */
    @Test
    fun `keeps every acknowledged write when all nodes lose power under load`() {
        start("first")
        for (key in listOf("a", "z")) eventually { running[0].put(Bytes.ofUtf8(key), Bytes.EMPTY) }
        val acknowledged = ConcurrentHashMap.newKeySet<Bytes>()
        val isOver = AtomicBoolean()
        val clients = List(60) { client ->
            thread {
                var number = 0
                while (!isOver.get()) {
                    val key = Bytes.ofUtf8("${if (client % 2 == 0) "a" else "z"}$client-${number++}")
                    val answer = running[client % 3].put(key, Bytes.EMPTY).handle { result, _ -> result }.get()
                    if (answer == WriteResult.Applied) acknowledged += key
                }
            }
        }

        val expected = try {
            awaitTrue("the clients wrote too little") { acknowledged.size > 2_000 }

            acknowledged.toList().also {
                for ((id, node) in ids.zip(running)) node.database.copyAfterPowerLoss(directory.resolve("first/$id"), directory.resolve("second-$id"))
            }
        } finally {
            isOver.set(true)
            clients.forEach(Thread::join)
        }
        close()

        start("second") { "second-$it" }
        val stored = expected.groupBy { it.toByteArray().first() }.values.flatMap { it.chunked(500) }.flatMap { keys ->
            // A chunk lies in one range, so its answer is not cut short by the other one.
            val values = eventually { running[1].getMany(keys) }
            assertEquals(keys.size, values.size)
            keys.zip(values)
        }

        assertEquals(expected.size, stored.size)
        assertEquals(emptyList(), stored.filter { it.second == null }.map { it.first })
    }

    private fun start(name: String, directoryOf: (String) -> String = { "$name/$it" }) {
        running = emptyList()
        for (id in ids) running += StoneforgeNode.start(NodeOptions(id, members, directory.resolve(directoryOf(id)), splitKeys = splitKeys))
    }

    private fun awaitTrue(problem: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (!condition()) {
            assertTrue(System.nanoTime() < deadline, problem)
            Thread.sleep(5)
        }
    }

    private fun <T> eventually(call: () -> CompletableFuture<T>): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)

        while (true) {
            try {
                return call().get(10, TimeUnit.SECONDS)
            } catch (failure: ExecutionException) {
                if (System.nanoTime() > deadline) throw failure
                Thread.sleep(50)
            }
        }
    }
}
