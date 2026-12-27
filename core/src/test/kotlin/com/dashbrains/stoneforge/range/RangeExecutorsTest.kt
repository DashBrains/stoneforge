package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.KeyRange
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RangeExecutorsTest {

    private val ranges = KeyRange.cutAt(listOf(Bytes.ofUtf8("b")))
    private val executors = RangeExecutors("n1")
    private val first = executors.forRange(ranges[0])
    private val second = executors.forRange(ranges[1])

    @AfterTest
    fun close() {
        executors.shutdown(timeoutSeconds = 10)
    }

    @Test
    fun `a range runs its tasks in order, one at a time`() {
        val order = mutableListOf<Int>()
        val done = CompletableFuture<Unit>()

        repeat(1_000) { number -> if (number % 2 == 0) first.execute { order += number } else first.submit { order += number } }
        first.execute { done.complete(Unit) }

        done.get(10, TimeUnit.SECONDS)
        assertEquals((0 until 1_000).toList(), order)
    }

    @Test
    fun `a range that waits does not hold up another one, nor its delayed tasks`() {
        val unblock = CountDownLatch(1)
        val delayed = CompletableFuture<Unit>()
        first.execute { unblock.await(20, TimeUnit.SECONDS) }

        second.execute { second.schedule({ delayed.complete(Unit) }, 1, TimeUnit.MILLISECONDS) }

        delayed.get(10, TimeUnit.SECONDS)
        unblock.countDown()
    }

    @Test
    fun `a task that fails does not stop the next one`() {
        val done = CompletableFuture<Unit>()

        first.execute { error("expected in this test") }
        first.schedule({ throw AssertionError("expected in this test") }, 0, TimeUnit.SECONDS)
        first.schedule({ done.complete(Unit) }, 10, TimeUnit.MILLISECONDS)

        done.get(10, TimeUnit.SECONDS)
    }

    @Test
    fun `the shutdown finishes the queued tasks of every range and drops the delayed ones`() {
        val finished = AtomicInteger()
        val late = AtomicInteger()
        for (executor in listOf(first, second)) {
            repeat(20) {
                executor.execute {
                    Thread.sleep(2)
                    executor.schedule(late::incrementAndGet, 0, TimeUnit.SECONDS)
                    finished.incrementAndGet()
                }
            }
            executor.schedule(late::incrementAndGet, 200, TimeUnit.MILLISECONDS)
        }

        assertEquals(true, executors.shutdown(timeoutSeconds = 10))
        val lateAtShutdown = late.get()
        assertEquals(40, finished.get())
        first.schedule(late::incrementAndGet, 0, TimeUnit.SECONDS)
        Thread.sleep(400)

        assertEquals(lateAtShutdown, late.get(), "a delayed task ran after the shutdown")
    }

    @Test
    fun `the shutdown reports a range that is still busy`() {
        val unblock = CountDownLatch(1)
        first.execute { unblock.await(20, TimeUnit.SECONDS) }

        assertEquals(false, executors.shutdown(timeoutSeconds = 0))
        unblock.countDown()
        assertEquals(true, executors.shutdown(timeoutSeconds = 10))
    }

    @Test
    fun `knows the threads of all its ranges`() {
        val seen = listOf(first, second).map { executor -> CompletableFuture<Boolean>().also { executor.execute { it.complete(executors.isCurrentThread) } } }

        assertEquals(listOf(true, true), seen.map { it.get(10, TimeUnit.SECONDS) })
        assertEquals(false, executors.isCurrentThread)
    }

    @Test
    fun `the node shares one platform thread for upkeep and waits for it at shutdown`() {
        val upkeep = executors.forUpkeep()
        assertSame(upkeep, executors.forUpkeep())
        val thread = CompletableFuture<Pair<Thread, Boolean>>()
        val unblock = CountDownLatch(1)
        upkeep.execute {
            thread.complete(Thread.currentThread() to executors.isCurrentThread)
            unblock.await(20, TimeUnit.SECONDS)
        }

        assertFalse(executors.shutdown(timeoutSeconds = 0))
        unblock.countDown()
        assertTrue(executors.shutdown(timeoutSeconds = 10))
        val (worker, isKnown) = thread.get(10, TimeUnit.SECONDS)
        assertEquals("stoneforge-n1-upkeep", worker.name)
        assertFalse(worker.isVirtual)
        assertTrue(isKnown)
    }
}
