package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.client.proto.GetManyRequest
import com.dashbrains.stoneforge.client.proto.GetManyResponse
import com.dashbrains.stoneforge.client.proto.StoreGrpc
import com.dashbrains.stoneforge.network.localAddresses
import io.grpc.Context
import io.grpc.Server
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.grpc.stub.StreamObserver
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RemoteReadBatchTest {

    private val addresses = localAddresses(listOf("n1", "n2"))
    private val servers = mutableMapOf<String, Server>()
    private val store = RemoteStore(addresses, timeout = Duration.ofSeconds(60))
    private val key = Bytes.ofUtf8("key")

    @AfterTest
    fun close() {
        store.close()
        servers.values.forEach { it.shutdownNow().awaitTermination(5, TimeUnit.SECONDS) }
    }

    @Test
    fun `keeps different consistencies in different requests`() {
        val requests = start("n1")
        store.awaitConnections(servers.keys)

        val active = fillSlots(requests).first()
        val strong = store.get(key)
        val bestEffort = store.get(key, Consistency.BEST_EFFORT)
        val eventual = store.get(key, Consistency.EVENTUAL)
        val consistencyRequests = List(2) { requests.takeRequest() }

        assertEquals(setOf(Consistency.BEST_EFFORT, Consistency.EVENTUAL), consistencyRequests.map { it.consistency }.toSet())
        for (request in consistencyRequests) {
            assertEquals(listOf(key), request.keys)
            request.answers(listOf(key))
        }
        active.answers(listOf(null))

        val strongRequest = requests.takeRequest()
        assertEquals(Consistency.STRONG, strongRequest.consistency)
        assertEquals(listOf(key), strongRequest.keys)
        strongRequest.answers(listOf(key))

        for (read in listOf(strong, bestEffort, eventual)) assertEquals(key, read.await())
    }

    @Test
    fun `all reads in a failed request retry on the next server`() {
        val failing = start("n1")
        val working = start("n2") { request -> request.answers(request.keys.map { valueFor(it) }) }
        store.awaitConnections()

        val active = fillSlots(failing).first()
        val keys = (0..3).map { Bytes.ofUtf8("failed $it") }
        val reads = keys.map { store.get(it) }
        active.answers(listOf(null))

        val batch = failing.takeRequest()
        assertEquals(keys, batch.keys)
        batch.fail()

        assertEquals(keys.map(::valueFor), reads.map { it.await() })
        val retried = mutableListOf<Bytes>()
        while (retried.size < keys.size) retried += working.takeRequest().keys
        assertEquals(keys.toSet(), retried.toSet())
    }

    @Test
    fun `getMany and reads with little time do not wait for each other`() {
        val requests = start("n1")

        RemoteStore(addresses.filterKeys { it == "n1" }, timeout = Duration.ofSeconds(2)).use { impatient ->
            impatient.awaitConnections()
            val reads = List(3) { impatient.get(key).thenApply(::listOf) } + List(3) { impatient.getMany(listOf(key)) }

            val sent = List(reads.size) { requests.takeRequest() }
            for (request in sent) request.answers(listOf(key))

            for (read in reads) assertEquals(listOf(key), read.await())
        }
    }

    @Test
    fun `best-effort reads that wait for a slot share the next request`() {
        val requests = start("n1")
        store.awaitConnections(servers.keys)
        val active = fillSlots(requests, Consistency.BEST_EFFORT)
        val keys = List(6) { Bytes.ofUtf8("queued $it") }
        val reads = keys.map { store.get(it, Consistency.BEST_EFFORT) }

        active.first().answers(listOf(null))
        val next = requests.takeRequest()
        assertEquals(Consistency.BEST_EFFORT, next.consistency)
        assertEquals(keys, next.keys)
        next.answers(next.keys.map(::valueFor))

        assertEquals(keys.map(::valueFor), reads.map { it.await() })
    }

    @Test
    fun `getMany returns the server's prefix of a bounded list`() {
        val requests = start("n1")
        store.awaitConnections(servers.keys)

        val keys = List(MAX_READ_BATCH_KEYS + 1) { Bytes.ofUtf8("key $it") }
        val read = store.getMany(keys, Consistency.EVENTUAL)
        val request = requests.takeRequest()

        assertEquals(keys.take(MAX_READ_BATCH_KEYS), request.keys)
        assertEquals(Consistency.EVENTUAL, request.consistency)
        val values = listOf(valueFor(keys.first()), null, Bytes.EMPTY)
        request.answers(values)

        assertEquals(values, read.await())
        assertFailsWith<IllegalArgumentException> { store.getMany(emptyList()) }
    }

    @Test
    fun `a callback can wait for another read from the same request`() {
        val requests = start("n1")
        store.awaitConnections(servers.keys)

        val active = fillSlots(requests).first()
        val secondKey = Bytes.ofUtf8("second")
        val first = store.get(key)
        val second = store.get(secondKey)
        val waiting = first.thenApply { listOf(it, second.await()) }
        active.answers(listOf(null))

        val request = requests.takeRequest()
        assertEquals(listOf(key, secondKey), request.keys)
        request.answers(request.keys.map(::valueFor))

        assertEquals(listOf(valueFor(key), valueFor(secondKey)), waiting.await())
    }

    @Test
    fun `a caller's gRPC context cannot cancel an unrelated queued read`() {
        val requests = start("n1")
        start("n2") { request -> request.answers(request.keys.map(::valueFor)) }
        store.awaitConnections()

        Context.ROOT.withCancellation().use { context ->
            val active = context.call { store.get(key) }
            val first = requests.takeRequest()
            repeat(3) {
                store.get(key)
                requests.takeRequest()
            }
            val secondKey = Bytes.ofUtf8("second")
            val queued = store.get(secondKey)

            context.cancel(null)
            first.answers(listOf(valueFor(key)))
            val second = requests.takeRequest()

            assertEquals(listOf(secondKey), second.keys)
            second.answers(listOf(valueFor(secondKey)))
            assertEquals(valueFor(key), active.await())
            assertEquals(valueFor(secondKey), queued.await())
        }
    }

    @Test
    fun `close fails reads waiting for a server or its reply`() {
        val requests = start("n1")
        store.awaitConnections(servers.keys)

        val active = List(4) { store.get(key).also { requests.takeRequest() } }
        val queued = listOf(store.get(key), store.getMany(listOf(key, Bytes.EMPTY)))

        store.close()

        for (read in queued + active) {
            assertIs<StoreException.Unavailable>(assertFailsWith<ExecutionException> { read.await() }.cause)
        }
    }

    @Test
    fun `concurrent reads keep their own keys and values`() {
        val address = addresses.getValue("n1")
        val service = object : StoreGrpc.StoreImplBase() {
            override fun getMany(request: GetManyRequest, responses: StreamObserver<GetManyResponse>) {
                val values = StoreProtocol.keys(request).map(::valueFor)
                responses.onNext(StoreProtocol.getManyResponse(values))
                responses.onCompleted()
            }
        }
        servers["n1"] = NettyServerBuilder.forAddress(address).addService(service).build().start()
        store.awaitConnections(servers.keys)
        val start = CountDownLatch(1)

        Executors.newFixedThreadPool(16).use { threads ->
            val jobs = List(16) { worker ->
                threads.submit {
                    assertTrue(start.await(10, TimeUnit.SECONDS))

                    repeat(30) { round ->
                        val first = Bytes.ofUtf8("$worker/$round")
                        val keys = listOf(first, key, first, Bytes.EMPTY)
                        val reads = keys.map { store.get(it) }

                        assertEquals(keys.map(::valueFor), reads.map { it.await() })
                    }
                }
            }
            start.countDown()
            jobs.forEach { it.get(60, TimeUnit.SECONDS) }
        }
    }

    private fun start(id: String, onRequest: (Request) -> Unit = {}): LinkedBlockingQueue<Request> {
        val requests = LinkedBlockingQueue<Request>()
        val service = object : StoreGrpc.StoreImplBase() {
            override fun getMany(request: GetManyRequest, responses: StreamObserver<GetManyResponse>) {
                val call = Request(request, responses)
                requests.add(call)
                onRequest(call)
            }
        }
        servers[id] = NettyServerBuilder.forAddress(addresses.getValue(id)).addService(service).build().start()

        return requests
    }

    private fun fillSlots(requests: LinkedBlockingQueue<Request>, consistency: Consistency = Consistency.STRONG): List<Request> =
        List(4) {
            store.get(key, consistency)

            requests.takeRequest()
        }

    private fun LinkedBlockingQueue<Request>.takeRequest(): Request =
        assertNotNull(poll(10, TimeUnit.SECONDS), "no request reached the server")

    private fun <T> CompletableFuture<T>.await(): T = get(10, TimeUnit.SECONDS)

    private fun valueFor(key: Bytes) = Bytes.of(byteArrayOf(42) + key.toByteArray())

    private class Request(request: GetManyRequest, private val responses: StreamObserver<GetManyResponse>) {
        val keys = StoreProtocol.keys(request)
        val consistency = StoreProtocol.consistency(request)

        fun answers(values: List<Bytes?>) = respond(StoreProtocol.getManyResponse(values))

        fun fail() = respond(GetManyResponse.newBuilder().setFailure(StoreProtocol.failure(StoreException.Unavailable())).build())

        private fun respond(response: GetManyResponse) {
            responses.onNext(response)
            responses.onCompleted()
        }
    }
}
