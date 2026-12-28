package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.raft.ReplicaTransport
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Clock
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One node without others, with real threads, so that its ranges share the syncs of the log. */
class NodeReplicasTest {

    @TempDir
    lateinit var directory: Path

    private val identity = NodeIdentity("n1", setOf("n1"), listOf("1", "2", "3", "4", "5", "6", "7").map(Bytes::ofUtf8))
    private val ranges = KeyRange.cutAt(identity.splitKeys)

    @Test
    fun `every acknowledged write of every range survives a power loss`() {
        val acknowledged = ConcurrentHashMap<Bytes, Bytes>()
        val expected = mutableMapOf<Path, Map<Bytes, Bytes>>()

        runNode(directory.resolve("original")) { database, replicas ->
            val isStopping = AtomicBoolean()

            Executors.newVirtualThreadPerTaskExecutor().use { threads ->
                val writers = List(4 * ranges.size) { writer ->
                    threads.submit {
                        var number = 0
                        while (!isStopping.get()) {
                            val key = Bytes.ofUtf8("${writer % ranges.size}-$writer-${number++}")
                            replicas.store.put(key, key).get(10, TimeUnit.SECONDS)
                            acknowledged[key] = key
                        }
                    }
                }
                repeat(5) { round ->
                    Thread.sleep(100)
                    val copy = directory.resolve("copy$round")
                    expected[copy] = acknowledged.toMap()
                    database.copyAfterPowerLoss(directory.resolve("original"), copy)
                }
                isStopping.set(true)
                writers.forEach { it.get(20, TimeUnit.SECONDS) }
            }
        }

        for ((copy, writes) in expected) {
            assertEquals(ranges.toSet(), writes.keys.map { key -> ranges.single { key in it } }.toSet(), "a range has no write to lose")
            assertEquals(emptySet(), writes.keys - keysAfterRestart(copy), "the power loss took acknowledged writes")
        }
    }

    /** In each round, nothing else syncs after the last write, so a later sync cannot hide that one came too early. */
    @Test
    fun `the last writes of all ranges survive a power loss right after their answers`() {
        val copies = List(10) { directory.resolve("copy$it") }
        val keys = List(200) { number -> Bytes.ofUtf8("${number % ranges.size}-$number") }

        runNode(directory.resolve("original")) { database, replicas ->
            for (range in ranges) replicas.store.get(range.start).get(10, TimeUnit.SECONDS)

            for (copy in copies) {
                val value = Bytes.ofUtf8(copy.name)
                keys.map { replicas.store.put(it, value) }.forEach { it.get(10, TimeUnit.SECONDS) }
                database.copyAfterPowerLoss(directory.resolve("original"), copy)
            }
        }

        for (copy in copies) {
            runNode(copy) { _, replicas ->
                val values = keys.map { replicas.store.get(it) }.map { it.get(10, TimeUnit.SECONDS) }
                assertEquals(0, values.count { it != Bytes.ofUtf8(copy.name) }, "the power loss took acknowledged writes")
            }
        }
    }

    @Test
    fun `refuses data that was created with other split keys`() {
        runNode(directory.resolve("data")) { _, _ -> }

        NodeDatabase.open(directory.resolve("data")).use { database ->
            val other = identity.copy(splitKeys = identity.splitKeys.drop(1))
            val runtime = RangeRuntime(RangeExecutors("test").forRouting(), System::nanoTime, Random())
            assertFailsWith<IllegalStateException> { NodeReplicas.open(other, database, runtime) { range, _, _ -> error("it opened range ${range.id}") } }
        }
    }

    @Test
    fun `drops a message for a range that the node does not have`() = runNode(directory.resolve("data")) { _, replicas ->
        val handled = AtomicInteger()

        for (unknown in listOf(-1L, ranges.size + 1L)) replicas.receive("n2", unknown, ReplicaMessage.DataExpired(1), handled::incrementAndGet)

        assertEquals(2, handled.get(), "the messages would take up memory forever")
        assertEquals(false, replicas.stopped.isDone)
    }

    @Test
    fun `tells when a message was handled, not when it arrived`() = runNode(directory.resolve("data")) { _, replicas ->
        val unblock = CountDownLatch(1)
        val handled = CountDownLatch(1)
        replicas[2].afterEarlierTasks { unblock.await(20, TimeUnit.SECONDS) }

        replicas.receive("n1", 2, ReplicaMessage.DataExpired(1), handled::countDown)

        assertEquals(false, handled.await(100, TimeUnit.MILLISECONDS))
        unblock.countDown()
        assertTrue(handled.await(10, TimeUnit.SECONDS))
    }

    /** It can stop because it lost its data. A vote that waits behind other tasks would then still count. */
    @Test
    fun `a node that stops takes no more messages`() = runNode(directory.resolve("data")) { _, replicas ->
        val unblock = CountDownLatch(1)
        replicas[2].afterEarlierTasks { unblock.await(20, TimeUnit.SECONDS) }
        val stopped = replicas.stop()
        val handled = AtomicInteger()

        replicas.receive("n2", 2, ReplicaMessage.DataExpired(1), handled::incrementAndGet)

        assertEquals(1, handled.get(), "the message waits for the range")
        unblock.countDown()
        stopped.get(10, TimeUnit.SECONDS)
    }

    /** The caller closes the database after the stop, and a replica that still runs would crash the process. */
    @Test
    fun `the stop waits for a replica that is just being added`() {
        val executors = RangeExecutors("n1")
        val isOpening = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val added = CompletableFuture<Replica>()

        NodeDatabase.open(directory.resolve("data")).use { database ->
            val runtime = RangeRuntime(executors.forRouting(), System::nanoTime, Random())
            val replicas = NodeReplicas.open(NodeIdentity("n1", setOf("n2"), emptyList()), database, runtime) { range, onRangesAdded, _ ->
                isOpening.countDown()
                goOn.await(20, TimeUnit.SECONDS)
                val own = ReplicaRuntime(executors.forRange(range), ReplicaTransport { _, _ -> null }, Clock.systemUTC(), Random())
                Replica.open(ReplicaConfig("n1", emptySet(), range), database, own, onRangesAdded).also(added::complete)
            }
            replicas.start().get(10, TimeUnit.SECONDS)
            val founder = GroupMembers.first(setOf("n2"), voting = setOf("n2"))
            val withNew = GroupMembers.first(setOf("n1", "n2"), voting = setOf("n2"))
            val report = RangeHolding(KeyRange.ALL, founder, withNew, 1, "n2", 1)
            replicas.receive("n2", NodeMessage.Holdings(incarnation = 1, revision = 1, part = 0, parts = 1, full = true, listOf(report))) {}
            assertTrue(isOpening.await(10, TimeUnit.SECONDS), "the node did not add the range")

            val stopped = replicas.stop()
            assertFalse(stopped.isDone, "the stop does not wait for the new replica")
            goOn.countDown()
            stopped.get(10, TimeUnit.SECONDS)

            assertTrue(added.get(10, TimeUnit.SECONDS).stopped.isDone, "the new replica still runs")
            assertTrue(executors.shutdown(timeoutSeconds = 10))
        }
    }

    /** A recovered replica applies the entries of its log only once it leads, so the test waits for a write of each range. */
    private fun keysAfterRestart(copy: Path): Set<Bytes> {
        val keys = mutableSetOf<Bytes>()

        runNode(copy) { database, replicas ->
            for (range in ranges) {
                replicas.store.get(range.start).get(10, TimeUnit.SECONDS)
                val own = AppliedState(database, range).scan(Scan(range.start, end = null, limit = 1_000_000), maxBytes = Int.MAX_VALUE)
                keys += own.entries.map { it.key }
            }
        }

        return keys
    }

    private fun runNode(data: Path, use: (NodeDatabase, NodeReplicas) -> Unit) = runSingleNode(identity, data, use = use)
}
