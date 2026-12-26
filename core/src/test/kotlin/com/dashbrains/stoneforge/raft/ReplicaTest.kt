package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.ReceivedFile
import io.microraft.RaftConfig
import io.microraft.executor.RaftNodeExecutor
import io.microraft.model.impl.DefaultRaftModelFactory
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.FlushOptions
import org.rocksdb.RocksDBException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ReplicaTest {

    @TempDir
    lateinit var directory: Path

    private val loop = EventLoop()
    private val sent = mutableListOf<ReplicaMessage>()
    private val spans = InMemorySpanExporter.create()
    private val database by lazy { NodeDatabase.open(directory) }

    @AfterTest
    fun close() = database.close()

    @Test
    fun `runs alone as a single-node store`() {
        val replica = open(ReplicaConfig("n1", setOf("n1")))
        replica.start()
        loop.runFor(5_000)

        val written = replica.put(Bytes.ofUtf8("a"), Bytes.ofUtf8("1"))
        loop.runFor(1_000)
        assertEquals(WriteResult.Applied, written.join())

        val read = replica.get(Bytes.ofUtf8("a"))
        loop.runFor(1_000)

        assertEquals(Bytes.ofUtf8("1"), read.join())
        assertEquals(listOf("stoneforge.write", "stoneforge.get"), spans.finishedSpanItems.map { it.name })
    }

    @Test
    fun `fails callbacks with a StoreException and marks the span`() {
        val replica = open(ReplicaConfig("n1", setOf("n1", "n2", "n3")))
        replica.start()

        var failure: Throwable? = null
        replica.get(Bytes.EMPTY).whenComplete { _, cause -> failure = cause }
        loop.runFor(7_800)
        assertEquals(null, failure, "gave up before a new leader could have taken over")
        loop.runFor(300)

        assertIs<StoreException.Unavailable>(failure)
        assertEquals(StatusCode.ERROR, spans.finishedSpanItems.single().status.statusCode)
    }

    @Test
    fun `refuses data that belongs to another node or cluster`() {
        open(ReplicaConfig("n1", setOf("n1", "n2", "n3"))).start()
        loop.runFor(1_000)

        assertFailsWith<IllegalStateException> { open(ReplicaConfig("n2", setOf("n1", "n2", "n3"))) }
        assertFailsWith<IllegalStateException> { open(ReplicaConfig("n1", setOf("n1"))) }
    }

    @Test
    fun `keeps working and restarts after it has shortened its log`() {
        val raft = RaftConfig.newBuilder().setCommitCountToTakeSnapshot(3).setTransferSnapshotsFromFollowersEnabled(false).build()
        val config = ReplicaConfig("n1", setOf("n1"), raft)
        val replica = open(config)
        replica.start()
        loop.runFor(1_000)

        val writes = (1..10).map { replica.put(Bytes.ofUtf8("key$it"), Bytes.ofUtf8("value$it")) }
        loop.runFor(1_000)
        assertEquals(List(10) { WriteResult.Applied }, writes.map { it.join() })
        replica.stop()
        loop.runFor(1_000)

        val afterStop = replica.put(Bytes.ofUtf8("key"), Bytes.EMPTY)
        assertIs<StoreException.Unavailable>(afterStop.handle { _, cause -> cause }.getNow(null))

        val restarted = open(config)
        restarted.start()
        loop.runFor(1_000)
        val read = restarted.get(Bytes.ofUtf8("key1"))
        loop.runFor(1_000)

        assertEquals(Bytes.ofUtf8("value1"), read.join())
    }

    @Test
    fun `leaves its data alone until it has recovered`() {
        prepareUninstalledData()
        val replica = open(ReplicaConfig("n1", setOf("n1", "n2", "n3")))

        // Until the start finishes, the data on disk may be half replaced.
        replica.receive("n2", ReplicaMessage.DataRequest(transferId = 1, Bytes.EMPTY))
        replica.receive("n2", ReplicaMessage.Raft(snapshotOffer("n2", snapshotIndex = 10, term = 2)))
        loop.runFor(100)
        assertEquals(emptyList(), sent)

        replica.start()
        loop.runFor(100)
        assertEquals(7, replica.appliedIndex)

        replica.receive("n2", ReplicaMessage.DataRequest(transferId = 1, Bytes.EMPTY))
        loop.runFor(100)
        assertEquals(7, sent.filterIsInstance<ReplicaMessage.Data>().single().appliedIndex)
    }

    /** The crash hit after the old data was gone and before the new data was there. */
    @Test
    fun `answers no read until it has installed the data that a crash interrupted`() {
        val key = Bytes.ofUtf8("a")
        AppliedState(database).apply(1, Write(listOf(Mutation.Put(key, Bytes.ofUtf8("old")))))
        prepareUninstalledData()
        AppliedState(database).replaceEntries(file = null)
        val replica = open(ReplicaConfig("n1", setOf("n1", "n2", "n3")))
        val early = listOf(Consistency.EVENTUAL, Consistency.BEST_EFFORT).map { replica.get(key, it) }.toMutableList()
        loop.runFor(10)

        replica.start()
        // A read that still runs stops the replica in the middle of its start, just before it replaces the data.
        val starting = Thread { loop.runFor(10) }
        database.read {
            starting.start()
            while (starting.state != Thread.State.WAITING) check(starting.isAlive) { "the start did not wait for the read" }
            early += replica.get(key, Consistency.EVENTUAL)
        }
        starting.join(10_000)

        for (read in early) assertIs<StoreException.Unavailable>(failureOf(read))
        assertEquals(Bytes.ofUtf8("1"), replica.get(key, Consistency.EVENTUAL).getNow(null))
    }

    @Test
    fun `refuses reads as soon as it starts to stop`() {
        val replica = open(ReplicaConfig("n1", setOf("n1")))
        replica.start()
        loop.runFor(1_000)
        assertEquals(true, replica.get(Bytes.EMPTY, Consistency.EVENTUAL).isDone, "an eventual read does not wait for the replica's thread")
        assertEquals(null, failureOf(replica.get(Bytes.EMPTY, Consistency.EVENTUAL)))

        replica.stop()
        assertIs<StoreException.Unavailable>(failureOf(replica.get(Bytes.EMPTY, Consistency.EVENTUAL)))
        loop.runFor(1_000)
        assertIs<StoreException.Unavailable>(failureOf(replica.get(Bytes.EMPTY, Consistency.EVENTUAL)))
    }

    @Test
    fun `deletes received files that it no longer needs when it opens`() {
        prepareUninstalledData()
        Files.createFile(database.receivedDirectory.resolve("abandoned.sst"))
        AppliedState(database).replaceWith(database.receivedDirectory.resolve("data.sst"), index = 7)

        open(ReplicaConfig("n1", setOf("n1", "n2", "n3")))

        assertEquals(emptyList(), database.receivedDirectory.listDirectoryEntries())
    }

    @Test
    fun `a replica that failed to apply an entry can start again after a repair`() {
        val raft = RaftConfig.newBuilder().setCommitCountToTakeSnapshot(20).setTransferSnapshotsFromFollowersEnabled(false).build()
        val config = ReplicaConfig("n1", setOf("n1"), raft)
        val file = NodeDatabase.open(directory.resolve("damaged")).use { damaged ->
            val replica = open(config, damaged)
            replica.start()
            loop.runFor(1_000)
            replica.put(Bytes.ofUtf8("a"), Bytes.ofUtf8("x".repeat(100)))
            loop.runFor(100)
            FlushOptions().use { damaged.rocks.flush(it, damaged.userData) }

            val dataFile = damaged.rocks.liveFilesMetaData.single { it.columnFamilyName().decodeToString() == "default" }
            directory.resolve("damaged").resolve(dataFile.fileName().removePrefix("/"))
        }

        // Reading "a" fails while its block is damaged, but writes to the log still work.
        val healthy = file.readBytes()
        file.writeBytes(healthy.copyOf().also { bytes -> (5..12).forEach { bytes[it]++ } })
        NodeDatabase.open(directory.resolve("damaged")).use { damaged ->
            val replica = open(config, damaged)
            replica.start()
            loop.runFor(1_000)
            val reads = listOf(Consistency.EVENTUAL, Consistency.STRONG).map { replica.get(Bytes.ofUtf8("a"), it) }
            loop.runFor(1_000)
            for (read in reads) assertIs<RocksDBException>(assertIs<StoreException.Unavailable>(failureOf(read)).cause)

            replica.write(Write(listOf(Mutation.Put(Bytes.ofUtf8("b"), Bytes.EMPTY)), listOf(Condition(Bytes.ofUtf8("a"), null))))
            repeat(30) { replica.put(Bytes.ofUtf8("c$it"), Bytes.EMPTY) }
            loop.runFor(1_000)
            assertEquals(false, replica.isRunning)
            assertEquals(true, replica.stopped.isDone)
            assertIs<StoreException.Unavailable>(failureOf(replica.get(Bytes.ofUtf8("c0"), Consistency.EVENTUAL)))
        }

        file.writeBytes(healthy)
        NodeDatabase.open(directory.resolve("damaged")).use { repaired ->
            val replica = open(config, repaired)
            replica.start()
            loop.runFor(1_000)
            val read = replica.get(Bytes.ofUtf8("c29"))
            loop.runFor(1_000)

            assertEquals(Bytes.EMPTY, read.join())
        }
    }

    @Test
    fun `stopping again gives the same answer`() {
        val replica = open(ReplicaConfig("n1", setOf("n1")))
        replica.start()
        val first = replica.stop()
        loop.runFor(1_000)

        // Nothing runs the loop anymore, as after a node shut its executor down.
        assertEquals(listOf(true, true), listOf(first, replica.stop()).map { it.isDone })
    }

    @Test
    fun `sends no data once it has started to stop`() {
        val replica = open(ReplicaConfig("n1", setOf("n1", "n2", "n3")))
        replica.start()
        loop.runFor(100)

        replica.receive("n2", ReplicaMessage.DataRequest(transferId = 1, Bytes.EMPTY))
        val stopped = replica.stop()
        loop.runFor(100)

        assertEquals(true, stopped.isDone)
        assertEquals(emptyList(), sent.filterIsInstance<ReplicaMessage.Data>())
    }

    /** Leaves the database as a crash would, after it recorded received data but before it installed it. */
    private fun prepareUninstalledData() {
        val models = DefaultRaftModelFactory()
        val store = RocksRaftStore(database)
        store.persistAndFlushLocalEndpoint(
            models.createRaftEndpointPersistentStateBuilder().setLocalEndpoint(NodeId("n1")).setVoting(true).build(),
        )
        store.persistAndFlushInitialGroupMembers(testMembers)
        store.persistSnapshotChunk(snapshotChunk(index = 5, term = 1, SnapshotContent.ReceivedData(7, "data.sst")))
        store.flush()

        ReceivedFile(database.receivedDirectory.resolve("data.sst")).run {
            append(listOf(Entry(Bytes.ofUtf8("a"), Bytes.ofUtf8("1"))))
            finish()
        }
    }

    private fun failureOf(call: CompletableFuture<*>): Throwable? = call.handle { _, failure -> failure }.getNow(null)

    private fun open(config: ReplicaConfig, database: NodeDatabase = this.database): Replica {
        val executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = loop.after(0, task::run)
            override fun submit(task: Runnable) = loop.after(0, task::run)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
        }
        val transport = ReplicaTransport { _, message -> sent.add(message) }
        val telemetry = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .build()

        return Replica.open(config, database, ReplicaRuntime(executor, transport, loop.clock, Random(1), telemetry))
    }
}
