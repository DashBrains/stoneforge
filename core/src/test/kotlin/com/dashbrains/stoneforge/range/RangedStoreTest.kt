package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.RangeStore
import com.dashbrains.stoneforge.raft.PendingCalls
import com.dashbrains.stoneforge.simulation.EventLoop
import io.microraft.executor.RaftNodeExecutor
import java.util.concurrent.TimeUnit
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.OutsideRangeException
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** Checks which range gets a call, with ranges that the tests control. */
class RangedStoreTest {

    private val loop = EventLoop()
    private val executor = object : RaftNodeExecutor {
        override fun execute(task: Runnable) = loop.after(0, task::run)
        override fun submit(task: Runnable) = execute(task)
        override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
    }
    private val waiting = PendingCalls(executor)

    private val ranges = KeyRange.cutAt(listOf("b", "m").map(::bytes))
    private val stores = ranges.associateWith(::FakeRange)
    private val store = RangedStore(loop.nanoTime, waiting) { key -> stores.values.last { it.range.start <= key } }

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

    /** The first range has lost "az" to a new range, and a call that began before still reaches it. */
    @Test
    fun `each call goes on in the new range if a split moves its key meanwhile`() {
        val az = bytes("az")
        val calls = listOf<(RangedStore) -> CompletableFuture<*>>(
            { it.get(az) },
            { it.get(az, Consistency.BEST_EFFORT) },
            { it.scan(Scan(az, end = null, limit = 1)) },
            { it.put(az, Bytes.EMPTY) },
            { it.split(az) },
            { it.getMany(listOf(az)) },
        )

        for ((number, call) in calls.withIndex()) {
            val old = FakeRange(KeyRange(1, Bytes.EMPTY, bytes("b")))
            val new = FakeRange(KeyRange(9, bytes("aa"), bytes("b")))
            var current = listOf(old)
            old.onCall = {
                old.range = old.range.copy(end = bytes("aa"))
                current = listOf(old, new)
            }

            val answer = call(RangedStore(loop.nanoTime, waiting) { key -> current.last { it.range.start <= key } })
            if (new.hasWaiting) new.answerAll()

            assertEquals(true, answer.isDone && !answer.isCompletedExceptionally, "call $number")
            assertEquals(listOf(listOf(az), listOf(az)), listOf(old, new).map { it.asked }, "call $number")
            assertEquals(old.times.single().ticksLeft, new.times.single().ticksLeft, "call $number got new time")
            // The leader of the old range said nothing about the new one, so a strong read has to stay one.
            assertEquals(old.consistencies, new.consistencies, "call $number")
        }
    }

    @Test
    fun `a write that a split cuts fails and names the split`() {
        val old = FakeRange(KeyRange(1, Bytes.EMPTY, end = null))
        val new = FakeRange(KeyRange(9, bytes("m"), end = null))
        var current = listOf(old)
        old.onCall = {
            old.range = old.range.copy(end = bytes("m"))
            current = listOf(old, new)
        }

        val call = RangedStore(loop.nanoTime, waiting) { key -> current.last { it.range.start <= key } }.write(Write(listOf(put("z"), put("a"))))

        assertEquals(bytes("m"), assertIs<StoreException.CrossesRanges>(call.exceptionNow()).splitKey)
        assertEquals(emptyList(), new.asked)
    }

    @Test
    fun `a split where a range starts asks nobody, and one at the empty key is refused`() {
        assertEquals(Unit, store.split(bytes("m")).getNow(null))
        assertEquals(emptyList(), stores.values.flatMap { it.asked })

        assertFailsWith<IllegalArgumentException> { store.split(Bytes.EMPTY) }
        assertFailsWith<IllegalArgumentException> { store.split(Bytes.of(ByteArray(Write.MAX_BYTES))) }
    }

    private fun put(key: String) = Mutation.Put(bytes(key), Bytes.EMPTY)

    private fun bytes(text: String) = Bytes.ofUtf8(text)

    /** Answers a read of many keys when the test says so. By default, the value of a key is the key. */
    private class FakeRange(override var range: KeyRange) : RangeStore {
        val asked = mutableListOf<Bytes>()
        val times = mutableListOf<CallTime>()
        val consistencies = mutableListOf<Consistency>()

        /** Runs once a call has arrived, before the range looks whether it holds the keys. */
        var onCall = {}
        private val waiting = ArrayDeque<Pair<List<Bytes>, CompletableFuture<List<Bytes?>>>>()

        val hasWaiting: Boolean get() = waiting.isNotEmpty()

        fun answerAll(value: Bytes? = null) = waiting.removeFirst().let { (keys, call) -> call.complete(keys.map { value ?: it }) }

        fun answer(count: Int) = waiting.removeFirst().let { (keys, call) -> call.complete(keys.take(count)) }

        fun fail() = waiting.removeFirst().second.completeExceptionally(StoreException.Unavailable())

        override fun get(key: Bytes, consistency: Consistency, time: CallTime): CompletableFuture<Bytes?> =
            read(listOf(key), consistency, time) { CompletableFuture.completedFuture(key) }

        override fun getMany(keys: List<Bytes>, consistency: Consistency, time: CallTime): CompletableFuture<List<Bytes?>> =
            read(keys, consistency, time) { CompletableFuture<List<Bytes?>>().also { waiting += keys to it } }

        override fun scan(scan: Scan, consistency: Consistency, time: CallTime): CompletableFuture<ScanPage> =
            read(listOf(scan.start), consistency, time) { CompletableFuture.completedFuture(ScanPage(emptyList(), null)) }

        override fun write(write: Write, time: CallTime): CompletableFuture<WriteResult> =
            answer(write.mutations.map { it.key }, time) { CompletableFuture.completedFuture(WriteResult.Applied) }

        override fun split(key: Bytes, time: CallTime): CompletableFuture<Unit> = answer(listOf(key), time) { CompletableFuture.completedFuture(Unit) }

        private fun <T> read(keys: List<Bytes>, consistency: Consistency, time: CallTime, whenHeld: () -> CompletableFuture<T>): CompletableFuture<T> {
            consistencies += consistency

            return answer(keys, time, whenHeld)
        }

        private fun <T> answer(keys: List<Bytes>, time: CallTime, whenHeld: () -> CompletableFuture<T>): CompletableFuture<T> {
            asked += keys
            times += time
            onCall()

            return if (keys.all { it in range }) whenHeld() else CompletableFuture.failedFuture(OutsideRangeException())
        }
    }
}
