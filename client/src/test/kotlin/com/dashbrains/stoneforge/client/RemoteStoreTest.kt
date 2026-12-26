package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.client.proto.GetManyRequest
import com.dashbrains.stoneforge.client.proto.GetManyResponse
import com.dashbrains.stoneforge.client.proto.SplitRequest
import com.dashbrains.stoneforge.client.proto.SplitResponse
import com.dashbrains.stoneforge.client.proto.StoreGrpc
import com.dashbrains.stoneforge.client.proto.WriteRequest
import com.dashbrains.stoneforge.client.proto.WriteResponse
import com.dashbrains.stoneforge.network.localAddresses
import io.grpc.Server
import io.grpc.Status
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.grpc.stub.StreamObserver
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Talks to scripted servers over real connections. */
class RemoteStoreTest {

    private val key = Bytes.ofUtf8("key")
    private val value = Bytes.ofUtf8("value")
    private val addresses = localAddresses(listOf("n1", "n2", "n3"))
    private val servers = mutableMapOf<String, Server>()
    private val store = RemoteStore(addresses, timeout = Duration.ofSeconds(3))

    @AfterTest
    fun close() {
        store.close()
        servers.values.forEach { it.shutdownNow().awaitTermination(5, TimeUnit.SECONDS) }
    }

    @Test
    fun `leaves a server that cannot serve and stays with the one that can`() {
        val failing = start("n1", ScriptedStore(StoreException.Unavailable()))
        val working = start("n2", ScriptedStore())
        val unused = start("n3", ScriptedStore())
        store.awaitConnections(servers.keys)

        assertEquals(WriteResult.Applied, store.put(key, value).await())
        val failures = failing.calls.get()
        assertEquals(value, store.get(key).await())

        assertEquals(2, working.calls.get())
        assertEquals(failures, failing.calls.get(), "the second call did not go to the working server first")
        assertEquals(0, unused.calls.get())
    }

    @Test
    fun `asks for the consistency that the caller chose`() {
        val server = start("n1", ScriptedStore())
        store.awaitConnections(servers.keys)

        store.get(key).await()
        store.get(key, Consistency.EVENTUAL).await()

        assertEquals(listOf(Consistency.STRONG, Consistency.EVENTUAL), server.consistencies)
    }

    @Test
    fun `tries the other nodes when one is down or cannot serve`() {
        start("n2", ScriptedStore(StoreException.Unavailable()))
        val leader = start("n3", ScriptedStore())

        assertEquals(WriteResult.Applied, store.put(key, value).await())

        assertEquals(1, leader.writes.get())
    }

    @Test
    fun `never repeats a write whose answer was lost`() {
        val nodes = listOf("n1", "n2", "n3").map { start(it, ScriptedStore(lostAnswers = Int.MAX_VALUE)) }

        assertIs<StoreException.OutcomeUnknown>(failureOf(store.put(key, value)))

        assertEquals(1, nodes.sumOf { it.writes.get() })
    }

    @Test
    fun `passes on a write outcome that the server does not know and asks another server next`() {
        val nodes = listOf("n1", "n2", "n3").map { start(it, ScriptedStore(StoreException.OutcomeUnknown())) }
        store.awaitConnections(servers.keys)

        assertIs<StoreException.OutcomeUnknown>(failureOf(store.put(key, value)))
        assertEquals(1, nodes.sumOf { it.calls.get() })

        repeat(2) { assertIs<StoreException.OutcomeUnknown>(failureOf(store.put(key, value))) }
        assertEquals(listOf(1, 1, 1), nodes.map { it.calls.get() })
    }

    @Test
    fun `passes on that a write crosses ranges without another attempt`() {
        val nodes = listOf("n1", "n2", "n3").map { start(it, ScriptedStore(StoreException.CrossesRanges(key))) }
        store.awaitConnections(servers.keys)

        repeat(2) { assertEquals(key, assertIs<StoreException.CrossesRanges>(failureOf(store.put(key, value))).splitKey) }

        assertEquals(listOf(2, 0, 0), nodes.map { it.writes.get() })
    }

    @Test
    fun `a write that a server gave up on late is not left in doubt by another attempt`() {
        val nodes = listOf("n1", "n2", "n3").map { start(it, ScriptedStore(StoreException.Unavailable(), delayMillis = 2_000)) }

        assertIs<StoreException.Unavailable>(failureOf(store.put(key, value)))

        assertEquals(1, nodes.sumOf { it.writes.get() })
    }

    @Test
    fun `a short timeout still leaves a server time to answer from its own data`() {
        start("n1", ScriptedStore(delayMillis = 1_200))

        RemoteStore(addresses, timeout = Duration.ofSeconds(2)).use {
            it.awaitConnections(servers.keys)
            assertEquals(value, it.get(key, Consistency.BEST_EFFORT).await())
        }
    }

    @Test
    fun `repeats a read whose answer was lost`() {
        listOf("n1", "n2", "n3").forEach { start(it, ScriptedStore(lostAnswers = 1)) }

        assertEquals(value, store.get(key).await())
    }

    @Test
    fun `asks another server when one does not answer`() {
        val frozen = start("n1", ScriptedStore(answers = false))
        listOf("n2", "n3").forEach { start(it, ScriptedStore()) }
        store.awaitConnections(servers.keys)

        assertEquals(value, store.get(key).await())
        assertEquals(1, frozen.calls.get())
    }

    @Test
    fun `asks another server first after a write got no answer`() {
        val nodes = listOf("n1", "n2", "n3").map { start(it, ScriptedStore(answers = false)) }
        store.awaitConnections(servers.keys)

        repeat(3) { assertIs<StoreException.OutcomeUnknown>(failureOf(store.put(key, value))) }

        assertEquals(listOf(1, 1, 1), nodes.map { it.writes.get() })
    }

    @Test
    fun `repeats a split until a server confirms it`() {
        val lost = start("n1", ScriptedStore(lostAnswers = 1))
        val unsure = start("n2", ScriptedStore(StoreException.OutcomeUnknown()))
        val working = start("n3", ScriptedStore())
        store.awaitConnections(servers.keys)

        store.split(key).await()

        assertEquals(listOf(listOf(key), listOf(key), listOf(key)), listOf(lost, unsure, working).map { it.splits })
    }

    @Test
    fun `a split that no server confirms fails, and tells whether it can have taken effect`() {
        listOf("n1", "n2", "n3").forEach { start(it, ScriptedStore(StoreException.Unavailable())) }
        store.awaitConnections(servers.keys)
        assertIs<StoreException.Unavailable>(failureOf(store.split(key)))

        servers.values.forEach { it.shutdownNow().awaitTermination(5, TimeUnit.SECONDS) }
        start("n1", ScriptedStore(StoreException.OutcomeUnknown()))
        listOf("n2", "n3").forEach { start(it, ScriptedStore(StoreException.Unavailable())) }
        store.awaitConnections(servers.keys)
        assertIs<StoreException.OutcomeUnknown>(failureOf(store.split(key)))
    }

    @Test
    fun `refuses an empty list of servers`() {
        assertFailsWith<IllegalArgumentException> { RemoteStore(emptyMap()) }
    }

    @Test
    fun `closing the store fails the calls that still run`() {
        val waiting = store.put(key, value)
        store.close()

        assertIs<StoreException.Unavailable>(failureOf(waiting))
        assertIs<StoreException.Unavailable>(failureOf(store.get(key)))
    }

    @Test
    fun `gives up when no server answers in time`() {
        val started = System.nanoTime()

        assertIs<StoreException.Unavailable>(failureOf(store.put(key, value)))

        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) in 2..6)
    }

    @Test
    fun `reaches a server that starts late`() {
        val result = store.put(key, value)
        Thread.sleep(1_000)
        start("n2", ScriptedStore())

        assertEquals(WriteResult.Applied, result.await())
    }

    /** Fails every call with [failure] if there is one, and breaks off the first [lostAnswers] calls. */
    private inner class ScriptedStore(private val failure: StoreException? = null, private val lostAnswers: Int = 0, private val answers: Boolean = true, private val delayMillis: Long = 0) :
        StoreGrpc.StoreImplBase() {

        val calls = AtomicInteger()
        val writes = AtomicInteger()
        val consistencies = CopyOnWriteArrayList<Consistency>()
        val splits = CopyOnWriteArrayList<Bytes>()

        override fun getMany(request: GetManyRequest, responses: StreamObserver<GetManyResponse>) {
            consistencies += StoreProtocol.consistency(request)
            responses.answer(
                if (failure == null) StoreProtocol.getManyResponse(StoreProtocol.keys(request).map { value }) else GetManyResponse.newBuilder().setFailure(StoreProtocol.failure(failure)).build(),
            )
        }

        override fun write(request: WriteRequest, responses: StreamObserver<WriteResponse>) {
            writes.incrementAndGet()
            responses.answer(
                if (failure == null) StoreProtocol.writeResponse(WriteResult.Applied) else WriteResponse.newBuilder().setFailure(StoreProtocol.failure(failure)).build(),
            )
        }

        override fun split(request: SplitRequest, responses: StreamObserver<SplitResponse>) {
            splits += StoreProtocol.splitKey(request)
            responses.answer(SplitResponse.newBuilder().apply { this@ScriptedStore.failure?.let { setFailure(StoreProtocol.failure(it)) } }.build())
        }

        private fun <T> StreamObserver<T>.answer(response: T) {
            if (calls.incrementAndGet() <= lostAnswers) return onError(Status.UNAVAILABLE.asException())
            if (!answers) return

            Thread.sleep(delayMillis)
            onNext(response)
            onCompleted()
        }
    }

    private fun start(id: String, service: ScriptedStore): ScriptedStore {
        servers[id] = NettyServerBuilder.forAddress(addresses.getValue(id)).addService(service).build().start()

        return service
    }

    private fun <T> CompletableFuture<T>.await(): T = get(10, TimeUnit.SECONDS)

    private fun failureOf(call: CompletableFuture<*>): Throwable? =
        assertFailsWith<ExecutionException> { call.get(10, TimeUnit.SECONDS) }.cause
}
