package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.client.RemoteStore
import com.dashbrains.stoneforge.network.localAddresses
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

class StoreServiceTest {

    @Test
    fun `passes the consistency of each read to the store`() {
        val asked = ConcurrentLinkedQueue<Pair<String, Consistency>>()
        val store = object : KeyValueStore by UnusedStore {
            override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> {
                asked += "getMany" to consistency
                return CompletableFuture.completedFuture(keys.map { null })
            }

            override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> {
                asked += "scan" to consistency
                return CompletableFuture.completedFuture(ScanPage(emptyList(), nextKey = null))
            }
        }
        serve(store) { client ->
            for (consistency in Consistency.entries) {
                client.get(Bytes.EMPTY, consistency).get(10, TimeUnit.SECONDS)
                client.scan(Scan(Bytes.EMPTY, end = null, limit = 1), consistency).get(10, TimeUnit.SECONDS)
            }
        }

        assertEquals(Consistency.entries.flatMap { listOf("getMany" to it, "scan" to it) }, asked.toList())
    }

    @Test
    fun `passes a split to the store and its failure back`() {
        val asked = ConcurrentLinkedQueue<Bytes>()
        val key = Bytes.ofUtf8("key")
        val store = object : KeyValueStore by UnusedStore {
            override fun split(key: Bytes): CompletableFuture<Unit> {
                asked += key
                return if (asked.size == 1) CompletableFuture.failedFuture(StoreException.Unavailable()) else CompletableFuture.completedFuture(Unit)
            }
        }

        serve(store) { client -> client.split(key).get(10, TimeUnit.SECONDS) }

        assertEquals(listOf(key, key), asked.toList(), "the client did not repeat the split that failed")
    }

    private fun serve(store: KeyValueStore, use: (RemoteStore) -> Unit) {
        val addresses = localAddresses(listOf("n1"))
        val server = NettyServerBuilder.forAddress(addresses.getValue("n1")).addService(StoreService(store)).build().start()

        try {
            RemoteStore(addresses).use(use)
        } finally {
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    private object UnusedStore : KeyValueStore {
        override fun get(key: Bytes, consistency: Consistency): CompletableFuture<Bytes?> = error("no such read expected")

        override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> = error("no such read expected")

        override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> = error("no scan expected")

        override fun write(write: Write): CompletableFuture<WriteResult> = error("no write expected")

        override fun split(key: Bytes): CompletableFuture<Unit> = error("no split expected")
    }
}
