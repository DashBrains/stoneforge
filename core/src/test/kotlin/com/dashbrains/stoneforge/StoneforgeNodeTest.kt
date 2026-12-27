package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.localAddresses
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** Runs nodes with real threads, clocks and network connections in one process. */
class StoneforgeNodeTest {

    @TempDir
    lateinit var directory: Path

    private val ids = listOf("n1", "n2", "n3")
    private val members = localAddresses(ids)
    private val running = mutableMapOf<String, StoneforgeNode>()

    @AfterTest
    fun close() = running.values.forEach(StoneforgeNode::close)

    @Test
    fun `a node that was down gets large writes from the log`() {
        ids.forEach { start(it) }
        stop("n3")

        // Together they are far larger than one message between two nodes can be.
        val value = Bytes.of(ByteArray(3 * 1024 * 1024) { it.toByte() })
        repeat(6) { number -> eventually<WriteResult> { it.put(Bytes.ofUtf8("key$number"), value) } }

        start("n3")
        stop("n1")
        // Only n2 and n3 are left, so an answer proves that n3 caught up.
        val page = eventually { it.scan(Scan(Bytes.EMPTY, end = null, limit = 1)) }
        assertEquals(value, page.entries.single().value)
    }

    @Test
    fun `a node that fell far behind gets the data`() {
        ids.forEach { start(it, snapshotEntryCount = 20) }
        stop("n3")
        val value = Bytes.of(ByteArray(300_000))
        val keys = (10 until 70).map { Bytes.ofUtf8("key$it") }
        keys.forEach { key -> eventually<WriteResult> { it.put(key, value) } }

        start("n3", snapshotEntryCount = 20)
        stop("n1")

        assertEquals(keys, readAllKeys())
    }

    @Test
    fun `all nodes restart with their data`() {
        ids.forEach { start(it) }
        eventually { it.put(Bytes.ofUtf8("a"), Bytes.ofUtf8("1")) }

        ids.forEach(::stop)
        ids.forEach { start(it) }

        assertEquals(Bytes.ofUtf8("1"), eventually { it.get(Bytes.ofUtf8("a")) })
    }

    @Test
    fun `an enabled node splits between groups on its upkeep thread`() {
        val options = NodeOptions(
            "a", localAddresses(listOf("a")), directory.resolve("a"),
            autoSplit = AutoSplit(100, KeyGrouping.FixedPrefix(1)),
        )
        val node = StoneforgeNode.start(options).also { running["a"] = it }
        val value = Bytes.of(ByteArray(55))
        val write = Write(listOf("a1", "b1").map { Mutation.Put(Bytes.ofUtf8(it), value) })
        assertEquals(WriteResult.Applied, node.write(write).get(10, TimeUnit.SECONDS))

        val scan = Scan(Bytes.EMPTY, end = null, limit = 100)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        var page: ScanPage
        do {
            page = node.scan(scan, Consistency.EVENTUAL).join()
            if (page.nextKey != null) break
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)

        assertEquals(Bytes.ofUtf8("b"), page.nextKey)
        assertEquals(listOf(Entry(Bytes.ofUtf8("a1"), value)), page.entries)
    }

    @Test
    fun `a closed node refuses calls and reports that it stopped`() {
        val node = start("n1")
        assertEquals(false, node.stopped.isDone)

        node.close()
        node.close()

        assertEquals(true, node.stopped.isDone)
        val failure = assertFailsWith<ExecutionException> { node.put(Bytes.EMPTY, Bytes.EMPTY).get(5, TimeUnit.SECONDS) }
        assertIs<StoreException.Unavailable>(failure.cause)
    }

    @Test
    fun `every call gets an answer when nodes close under load`() {
        ids.forEach { start(it) }
        eventually { it.put(Bytes.ofUtf8("key"), Bytes.EMPTY) }
        val nodes = running.values.toList()
        val calls = ConcurrentLinkedQueue<CompletableFuture<*>>()
        val isStopping = AtomicBoolean()

        Executors.newVirtualThreadPerTaskExecutor().use { threads ->
            val clients = nodes.map { node ->
                threads.submit {
                    while (!isStopping.get()) {
                        calls += node.put(Bytes.ofUtf8("key"), Bytes.EMPTY)
                        for (consistency in Consistency.entries) calls += node.get(Bytes.ofUtf8("key"), consistency)
                        calls += node.scan(Scan(Bytes.EMPTY, end = null, limit = 10), Consistency.EVENTUAL)
                        LockSupport.parkNanos(50_000)
                    }
                }
            }
            nodes.forEach { node ->
                Thread.sleep(300)
                node.close()
            }
            isStopping.set(true)
            clients.forEach { it.get(5, TimeUnit.SECONDS) }
        }

        val failures = calls.map { call -> call.handle { _, failure -> failure }.get(5, TimeUnit.SECONDS) }
        assertContains(failures, null, "no call succeeded")
        assertEquals(emptyList(), failures.filter { it != null && it !is StoreException })
    }

    @Test
    fun `every node accepts writes and sees those of the others`() {
        ids.forEach { start(it) }

        for ((number, writer) in running.values.withIndex()) {
            val key = Bytes.ofUtf8("key$number")
            assertEquals(WriteResult.Applied, writer.put(key, Bytes.EMPTY).get(10, TimeUnit.SECONDS))
            for (reader in running.values) assertEquals(Bytes.EMPTY, reader.get(key).get(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `a node that lost the others answers reads that accept outdated data`() {
        val key = Bytes.ofUtf8("key")
        ids.forEach { start(it) }
        val last = running.getValue("n1")
        assertEquals(WriteResult.Applied, last.put(key, Bytes.EMPTY).get(10, TimeUnit.SECONDS))
        listOf("n2", "n3").forEach(::stop)

        assertEquals(Bytes.EMPTY, last.get(key, Consistency.EVENTUAL).get(1, TimeUnit.SECONDS))
        assertEquals(Bytes.EMPTY, last.get(key, Consistency.BEST_EFFORT).get(3, TimeUnit.SECONDS))
        val strong = assertFailsWith<ExecutionException> { last.get(key).get(10, TimeUnit.SECONDS) }
        assertIs<StoreException.Unavailable>(strong.cause)
    }

    @Test
    fun `closed nodes leave no thread that keeps the application running`() {
        val before = nonDaemonThreads()

        ids.forEach { start(it) }
        eventually { it.put(Bytes.ofUtf8("key"), Bytes.EMPTY) }
        ids.forEach(::stop)

        assertEquals(emptySet(), nonDaemonThreads() - before)
    }

    @Test
    fun `a node that cannot use its address releases its data`() {
        val first = start("n1")
        val options = NodeOptions("n1", members, directory.resolve("other"))

        assertFails { StoneforgeNode.start(options) }
        first.close()

        StoneforgeNode.start(options).close()
    }

    @Test
    fun `closing a node in a callback fails at once and leaves it running`() {
        val node = StoneforgeNode.start(NodeOptions("a", localAddresses(listOf("a")), directory.resolve("a"))).also { running["a"] = it }

        assertIs<IllegalStateException>(node.closeInCallback(Bytes.ofUtf8("key")))
        assertEquals(Bytes.EMPTY, node.get(Bytes.ofUtf8("key")).get(10, TimeUnit.SECONDS))
    }

    private fun nonDaemonThreads(): Set<Thread> = Thread.getAllStackTraces().keys.filterNot { it.isDaemon }.toSet()

    private fun start(id: String, snapshotEntryCount: Int = 50_000): StoneforgeNode {
        val options = NodeOptions(id, members, directory.resolve(id), snapshotEntryCount)

        return StoneforgeNode.start(options).also { running[id] = it }
    }

    private fun stop(id: String) = checkNotNull(running.remove(id)).close()

    /** Pages end early because of the size of the values. */
    private fun readAllKeys(): List<Bytes> = buildList {
        var start: Bytes? = Bytes.EMPTY
        while (start != null) {
            val page = eventually { it.scan(Scan(checkNotNull(start), end = null, limit = 1_000)) }
            addAll(page.entries.map { it.key })
            start = page.nextKey
        }
    }

    @Test
    fun `a node that was too busy to close can close later and ends its calls`() {
        val node = StoneforgeNode.start(NodeOptions("a", localAddresses(listOf("a")), directory.resolve("a"))).also { running["a"] = it }
        val unblock = CountDownLatch(1)
        eventually { it.put(Bytes.ofUtf8("key"), Bytes.EMPTY) }
        node.keepBusy(Bytes.EMPTY, unblock)
        val waiting = node.put(Bytes.ofUtf8("key"), Bytes.EMPTY)

        assertFailsWith<IllegalStateException> { node.close(timeoutSeconds = 1) }
        unblock.countDown()
        node.close()

        assertEquals(true, node.stopped.isDone)
        assertEquals(true, waiting.isDone)
    }

    /** Asks every node until one of them answers. */
    private fun <T> eventually(call: (KeyValueStore) -> CompletableFuture<T>): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        var last: Throwable? = null

        while (System.nanoTime() < deadline) {
            for (node in running.values) {
                try {
                    return call(node).get(10, TimeUnit.SECONDS)
                } catch (failure: Exception) {
                    last = failure
                }
            }
            Thread.sleep(50)
        }

        throw AssertionError("no node answered within 30 seconds", last)
    }
}
