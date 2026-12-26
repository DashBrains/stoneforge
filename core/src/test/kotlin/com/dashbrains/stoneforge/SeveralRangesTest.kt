package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.localAddresses
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** Runs nodes with several ranges, real threads and network connections in one process. */
class SeveralRangesTest {

    @TempDir
    lateinit var directory: Path

    private val ids = listOf("n1", "n2", "n3")
    private val members = localAddresses(ids)
    private val running = mutableMapOf<String, StoneforgeNode>()

    /** One in each of the three ranges. */
    private val keys = listOf("a", "m", "z").map(Bytes::ofUtf8)
    private val splitKeys = listOf("b", "n").map(Bytes::ofUtf8)

    @AfterTest
    fun close() = running.values.forEach(StoneforgeNode::close)

    @Test
    fun `every node serves the keys of all ranges, also after a restart`() {
        ids.forEach(::start)
        for ((number, node) in running.values.withIndex()) {
            for (key in keys) assertEquals(WriteResult.Applied, node.put(key, Bytes.ofUtf8("$number")).get(10, TimeUnit.SECONDS))
            assertEquals(List(3) { Bytes.ofUtf8("$number") }, node.getMany(keys).get(10, TimeUnit.SECONDS))
            assertEquals(splitKeys.first(), node.scan(Scan(Bytes.EMPTY, end = null, limit = 5)).get(10, TimeUnit.SECONDS).nextKey)
            val crossing = assertFailsWith<ExecutionException> { node.write(Write(keys.map(Mutation::Delete))).get(10, TimeUnit.SECONDS) }
            assertEquals(splitKeys.first(), assertIs<StoreException.CrossesRanges>(crossing.cause).splitKey)
        }

        ids.forEach { checkNotNull(running.remove(it)).close() }
        ids.forEach(::start)

        assertEquals(List(3) { Bytes.ofUtf8("2") }, running.getValue("n2").getMany(keys).get(10, TimeUnit.SECONDS))
    }

    /** Only n1 and n2 run, so each write of a range needs answers from n2. */
    @Test
    fun `a range that is stuck does not hold up the messages of the others`() {
        listOf("n1", "n2").forEach(::start)
        val (first, second) = running.values.toList()
        for (key in keys) first.put(key, Bytes.EMPTY).get(10, TimeUnit.SECONDS)
        val unblock = CountDownLatch(1)

        try {
            block(second, keys[0], unblock)
            val stuck = List(50) { first.put(keys[0], Bytes.EMPTY) }
            repeat(20) { for (key in keys.drop(1)) first.put(key, Bytes.EMPTY).get(5, TimeUnit.SECONDS) }

            assertEquals(0, stuck.count { it.isDone && !it.isCompletedExceptionally }, "the range was not stuck")
        } finally {
            unblock.countDown()
        }
        assertEquals(WriteResult.Applied, eventually { first.put(keys[0], Bytes.EMPTY) })
    }

    @Test
    fun `a callback of any range cannot close the node`() {
        val node = StoneforgeNode.start(NodeOptions("n1", localAddresses(listOf("n1")), directory, splitKeys = splitKeys)).also { running["n1"] = it }

        for (key in keys) {
            val closed = eventually { node.put(key, Bytes.EMPTY).thenApply { node.close() }.handle { _, failure -> failure } }
            assertIs<IllegalStateException>(closed.cause)
        }

        assertEquals(List(3) { Bytes.EMPTY }, node.getMany(keys).get(10, TimeUnit.SECONDS))
    }

    @Test
    fun `a callback that tries to close the node does not hold up another close`() {
        val node = StoneforgeNode.start(NodeOptions("n1", localAddresses(listOf("n1")), directory, splitKeys = splitKeys))
        val refused = node.stopped.thenRun { node.close() }.handle { _, failure -> failure }

        node.close()

        assertIs<IllegalStateException>(refused.get(10, TimeUnit.SECONDS).cause)
    }

    @Test
    fun `a list of split keys that turned invalid leaves the data directory unused`() {
        val changing = splitKeys.toMutableList()
        val options = NodeOptions("n1", localAddresses(listOf("n1")), directory, splitKeys = changing)
        changing.reverse()

        assertFailsWith<IllegalArgumentException> { StoneforgeNode.start(options) }

        StoneforgeNode.start(options.copy(splitKeys = splitKeys)).close()
    }

    @Test
    fun `refuses to start with other split keys, unsorted ones and repeated ones`() {
        val options = NodeOptions("n1", localAddresses(listOf("n1")), directory, splitKeys = splitKeys)
        StoneforgeNode.start(options).close()

        for (other in listOf(emptyList(), splitKeys.take(1), splitKeys + Bytes.ofUtf8("x"))) {
            assertFailsWith<IllegalStateException> { StoneforgeNode.start(options.copy(splitKeys = other)) }
        }
        for (invalid in listOf(splitKeys.reversed(), splitKeys + splitKeys.last(), listOf(Bytes.EMPTY))) {
            assertFailsWith<IllegalArgumentException> { options.copy(splitKeys = invalid) }
        }

        StoneforgeNode.start(options).close()
    }

    /** Keeps the thread of the range of [key] busy until [unblock]. A callback runs on the calling thread instead if its call is done already. */
    private fun block(node: StoneforgeNode, key: Bytes, unblock: CountDownLatch) {
        val isBlocked = CountDownLatch(1)
        val testThread = Thread.currentThread()

        while (!isBlocked.await(10, TimeUnit.MILLISECONDS)) {
            node.get(key).thenRun {
                if (Thread.currentThread() === testThread) return@thenRun

                isBlocked.countDown()
                unblock.await(30, TimeUnit.SECONDS)
            }
        }
    }

    private fun start(id: String) {
        running[id] = StoneforgeNode.start(NodeOptions(id, members, directory.resolve(id), splitKeys = splitKeys))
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
