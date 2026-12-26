package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.NodeDatabase
import io.microraft.RaftConfig
import io.microraft.RaftEndpoint
import io.microraft.exception.RaftStoreException
import io.microraft.executor.RaftNodeExecutor
import io.microraft.model.message.RaftMessage
import io.microraft.transport.Transport
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs

class ReplicaTest {

    @TempDir
    lateinit var directory: Path

    private val loop = EventLoop()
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
        loop.runFor(1_000)

        assertIs<StoreException.NotLeader>(failure)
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
    fun `stops instead of hanging when the log is full`() {
        val raft = RaftConfig.newBuilder().setCommitCountToTakeSnapshot(3).build()
        val replica = open(ReplicaConfig("n1", setOf("n1"), raft))
        replica.start()
        loop.runFor(1_000)

        // The leader's own first entry takes one of the three places.
        val writes = (1..3).map { replica.put(Bytes.ofUtf8("key"), Bytes.ofUtf8("value$it")) }
        assertFailsWith<RaftStoreException> { loop.runFor(1_000) }

        assertEquals(listOf(WriteResult.Applied, WriteResult.Applied), writes.take(2).map { it.join() })
        assertIs<StoreException.OutcomeUnknown>(writes[2].handle { _, cause -> cause }.getNow(null))
        assertFalse(replica.isRunning)

        val afterStop = replica.put(Bytes.ofUtf8("key"), Bytes.ofUtf8("value4"))
        assertIs<StoreException.Unavailable>(afterStop.handle { _, cause -> cause }.getNow(null))
    }

    private fun open(config: ReplicaConfig): Replica {
        val executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = loop.after(0, task::run)
            override fun submit(task: Runnable) = loop.after(0, task::run)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
        }
        val transport = object : Transport {
            override fun send(target: RaftEndpoint, message: RaftMessage) = Unit
            override fun isReachable(endpoint: RaftEndpoint) = false
        }
        val telemetry = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .build()

        return Replica.open(config, database, ReplicaRuntime(executor, transport, loop.clock, Random(1), telemetry))
    }
}
