package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.KeyRange
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** Checks which range gets a call, with ranges that the tests control. */
class RangedStoreTest {

    private val ranges = KeyRange.cutAt(listOf("b", "m").map(::bytes))
    private val stores = ranges.associateWith { FakeRange() }
    private val store = RangedStore(stores)

    @Test
    fun `each call goes to the range of its key`() {
        for (key in listOf("", "azz", "b", "lzz", "m", "z")) {
            store.get(bytes(key))
            store.scan(Scan(bytes(key), end = null, limit = 1))
            store.put(bytes(key), Bytes.EMPTY)
        }

        val expected = listOf(listOf("", "azz"), listOf("b", "lzz"), listOf("m", "z")).map { keys -> keys.flatMap { key -> List(3) { bytes(key) } } }
        assertEquals(expected, stores.values.map { it.asked })
    }

    @Test
    fun `values of several ranges come back in the order of the keys`() {
        val keys = listOf("z", "a", "c", "z", "azz", "b").map(::bytes)

        val call = store.getMany(keys, Consistency.EVENTUAL)
        assertEquals(listOf(listOf("a", "azz"), listOf("c", "b"), listOf("z", "z")).map { it.map(::bytes) }, stores.values.map { it.asked })
        stores.values.reversed().forEach { it.answerAll() }

        assertEquals(keys, call.getNow(null))
        assertFailsWith<IllegalArgumentException> { store.getMany(emptyList()) }
    }

    @Test
    fun `an answer ends before the first key that has no value`() {
        val keys = listOf("a", "c", "z", "aa", "d", "zz").map(::bytes)
        val (first, second, third) = stores.values.toList()

        val short = store.getMany(keys)
        first.answerAll()
        second.answer(count = 1)
        third.answerAll()
        assertEquals(keys.take(4), short.getNow(null))

        val failed = store.getMany(keys)
        first.answerAll()
        second.fail()
        third.answerAll()
        assertEquals(keys.take(1), failed.getNow(null))

        val failedFirst = store.getMany(keys)
        first.fail()
        second.answerAll()
        third.answerAll()
        assertIs<StoreException.Unavailable>(failedFirst.handle { _, failure -> failure }.getNow(null))
    }

    @Test
    fun `an answer from several ranges ends at about 1 MiB in total`() {
        val keys = List(10) { bytes(if (it % 2 == 0) "a$it" else "c$it") }
        val large = Bytes.of(ByteArray(300_000))

        val call = store.getMany(keys)
        stores.values.take(2).forEach { it.answerAll(large) }

        assertEquals(4, call.join().size)
    }

    @Test
    fun `a write with keys in two ranges reaches neither and names where to cut it`() {
        val crossing = listOf(
            Write(listOf(put("b"), put("a"))) to "b",
            Write(listOf(put("a"), put("z"))) to "b",
            Write(listOf(put("lzz"), Mutation.Delete(bytes("m")))) to "m",
            Write(listOf(put("c")), listOf(Condition(bytes("a"), null))) to "b",
            Write(listOf(put("c")), listOf(Condition(bytes("m"), null))) to "m",
        )

        for ((write, splitKey) in crossing) {
            val failure = store.write(write).handle { _, failure -> failure }.getNow(null)
            assertEquals(bytes(splitKey), assertIs<StoreException.CrossesRanges>(failure).splitKey)
        }
        assertEquals(emptyList(), stores.values.flatMap { it.asked })

        store.write(Write(listOf(put("b"), put("lzz")), listOf(Condition(bytes("c"), null))))
        assertEquals(2, stores.values.toList()[1].asked.size)
    }

    private fun put(key: String) = Mutation.Put(bytes(key), Bytes.EMPTY)

    private fun bytes(text: String) = Bytes.ofUtf8(text)

    /** Answers a read of many keys when the test says so. By default, the value of a key is the key. */
    private class FakeRange : KeyValueStore {
        val asked = mutableListOf<Bytes>()
        private val waiting = ArrayDeque<Pair<List<Bytes>, CompletableFuture<List<Bytes?>>>>()

        fun answerAll(value: Bytes? = null) = waiting.removeFirst().let { (keys, call) -> call.complete(keys.map { value ?: it }) }

        fun answer(count: Int) = waiting.removeFirst().let { (keys, call) -> call.complete(keys.take(count)) }

        fun fail() = waiting.removeFirst().second.completeExceptionally(StoreException.Unavailable())

        override fun get(key: Bytes, consistency: Consistency): CompletableFuture<Bytes?> {
            asked += key
            return CompletableFuture.completedFuture(key)
        }

        override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> {
            asked += keys
            return CompletableFuture<List<Bytes?>>().also { waiting += keys to it }
        }

        override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> {
            asked += scan.start
            return CompletableFuture.completedFuture(ScanPage(emptyList(), null))
        }

        override fun write(write: Write): CompletableFuture<WriteResult> {
            asked += write.mutations.map { it.key }
            return CompletableFuture.completedFuture(WriteResult.Applied)
        }
    }
}
