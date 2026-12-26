package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.client.proto.GetRequest
import com.dashbrains.stoneforge.client.proto.GetResponse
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
    private val servers = mutableListOf<Server>()
    private val store = RemoteStore(addresses, timeout = Duration.ofSeconds(3))

    @AfterTest
    fun close() {
        store.close()
        servers.forEach { it.shutdownNow().awaitTermination(5, TimeUnit.SECONDS) }
    }

    @Test
    fun `follows the hint to the leader and stays there`() {
        val follower = start("n1", ScriptedStore(StoreException.NotLeader("n3")))
        start("n2", ScriptedStore(StoreException.NotLeader(null)))
        val leader = start("n3", ScriptedStore())

        assertEquals(WriteResult.Applied, store.put(key, value).await())
        val redirects = follower.calls.get()
        assertEquals(value, store.get(key).await())

        assertEquals(1, leader.writes.get())
        assertEquals(redirects, follower.calls.get(), "the second call did not go to the leader first")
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
    fun `passes on a write outcome that the server does not know`() {
        val nodes = listOf("n1", "n2", "n3").map { start(it, ScriptedStore(StoreException.OutcomeUnknown())) }

        assertIs<StoreException.OutcomeUnknown>(failureOf(store.put(key, value)))

        assertEquals(1, nodes.sumOf { it.calls.get() })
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

        assertEquals(value, store.get(key).await())
        assertEquals(1, frozen.calls.get())
    }

    @Test
    fun `asks another server first after a write got no answer`() {
        val nodes = listOf("n1", "n2", "n3").map { start(it, ScriptedStore(answers = false)) }

        repeat(3) { assertIs<StoreException.OutcomeUnknown>(failureOf(store.put(key, value))) }

        assertEquals(listOf(1, 1, 1), nodes.map { it.writes.get() })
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
    private inner class ScriptedStore(private val failure: StoreException? = null, private val lostAnswers: Int = 0, private val answers: Boolean = true) :
        StoreGrpc.StoreImplBase() {

        val calls = AtomicInteger()
        val writes = AtomicInteger()

        override fun get(request: GetRequest, responses: StreamObserver<GetResponse>) = responses.answer(
            if (failure == null) StoreProtocol.getResponse(value) else GetResponse.newBuilder().setFailure(StoreProtocol.failure(failure)).build(),
        )

        override fun write(request: WriteRequest, responses: StreamObserver<WriteResponse>) {
            writes.incrementAndGet()
            responses.answer(
                if (failure == null) StoreProtocol.writeResponse(WriteResult.Applied) else WriteResponse.newBuilder().setFailure(StoreProtocol.failure(failure)).build(),
            )
        }

        private fun <T> StreamObserver<T>.answer(response: T) {
            if (calls.incrementAndGet() <= lostAnswers) return onError(Status.UNAVAILABLE.asException())
            if (!answers) return

            onNext(response)
            onCompleted()
        }
    }

    private fun start(id: String, service: ScriptedStore): ScriptedStore {
        servers += NettyServerBuilder.forAddress(addresses.getValue(id)).addService(service).build().start()

        return service
    }

    private fun <T> CompletableFuture<T>.await(): T = get(10, TimeUnit.SECONDS)

    private fun failureOf(call: CompletableFuture<*>): Throwable? =
        assertFailsWith<ExecutionException> { call.get(10, TimeUnit.SECONDS) }.cause
}
