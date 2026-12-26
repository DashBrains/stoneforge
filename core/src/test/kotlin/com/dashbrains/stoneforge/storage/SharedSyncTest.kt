package com.dashbrains.stoneforge.storage

import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Calls [SharedSync] from real threads. The tests decide when each sync ends. */
class SharedSyncTest {

    private val threads = Executors.newVirtualThreadPerTaskExecutor()

    /** The syncs that run, in the order they started. Completing one lets it end. */
    private val started = LinkedBlockingQueue<CompletableFuture<Unit>>()
    private val sharedSync = SharedSync { CompletableFuture<Unit>().also(started::add).join() }

    @AfterTest
    fun close() {
        threads.shutdownNow()
    }

    @Test
    fun `callers share the sync that starts after they came`() {
        val first = call()
        val firstSync = nextSync()
        val others = List(50) { call() }
        awaitWaiting(others)
        assertEquals(null, started.poll(), "two syncs ran at once")

        firstSync.complete(Unit)
        first.get(10, TimeUnit.SECONDS)
        val secondSync = nextSync()
        assertEquals(0, others.count { it.isDone }, "a sync that started before the call does not cover its write")

        secondSync.complete(Unit)
        others.forEach { it.get(10, TimeUnit.SECONDS) }
        assertEquals(null, started.poll(), "the callers did not share one sync")
    }

    /** Otherwise each caller waits for the disk once more than it has to, and with many ranges nobody gets done in time. */
    @Test
    fun `callers that are covered return while the next sync runs`() {
        val first = call()
        val firstSync = nextSync()
        val covered = List(50) { call() }
        awaitWaiting(covered)
        firstSync.complete(Unit)
        first.get(10, TimeUnit.SECONDS)
        val secondSync = nextSync()
        val late = List(50) { call() }
        awaitWaiting(late)

        secondSync.complete(Unit)
        val thirdSync = nextSync()
        covered.forEach { it.get(10, TimeUnit.SECONDS) }

        assertEquals(0, late.count { it.isDone })
        thirdSync.complete(Unit)
        late.forEach { it.get(10, TimeUnit.SECONDS) }
    }

    @Test
    fun `a failed sync fails everyone who waited for it and everyone after it`() {
        val first = call()
        val firstSync = nextSync()
        val waiting = List(20) { call() }
        awaitWaiting(waiting)

        firstSync.completeExceptionally(IllegalStateException("disk failed"))

        for (caller in listOf(first) + waiting + call()) {
            val failure = assertFailsWith<ExecutionException> { caller.get(10, TimeUnit.SECONDS) }
            assertIs<IOException>(failure.cause)
        }
        assertEquals(null, started.poll(), "a sync ran although writes may be lost")
    }

    /** Every write gets a number. A sync makes all writes durable that were there when it started. */
    @Test
    fun `no caller returns before its write is durable`() {
        val written = AtomicLong()
        val durable = AtomicLong()
        val syncCount = AtomicInteger()
        val syncing = SharedSync {
            val covered = written.get()
            LockSupport.parkNanos(200_000)
            durable.set(covered)
            syncCount.incrementAndGet()
        }

        val callers = List(32) {
            threads.submit {
                repeat(200) {
                    val write = written.incrementAndGet()
                    syncing.awaitDurable()
                    check(durable.get() >= write) { "write $write is not durable, the last one that is has number ${durable.get()}" }
                }
            }
        }
        callers.forEach { it.get(60, TimeUnit.SECONDS) }

        assertTrue(syncCount.get() < 32 * 200 / 4, "${syncCount.get()} syncs for ${32 * 200} calls are hardly shared")
    }

    private class Caller(val thread: Thread, val result: CompletableFuture<Unit>) {
        val isDone: Boolean get() = result.isDone

        fun get(timeout: Long, unit: TimeUnit) = result.get(timeout, unit)
    }

    private fun call(): Caller {
        val result = CompletableFuture<Unit>()
        val thread = Thread.startVirtualThread {
            runCatching(sharedSync::awaitDurable).onSuccess(result::complete).onFailure(result::completeExceptionally)
        }

        return Caller(thread, result)
    }

    private fun nextSync(): CompletableFuture<Unit> = checkNotNull(started.poll(10, TimeUnit.SECONDS)) { "no sync started" }

    /** The state of the thread is not enough, because a caller that has not asked for its sync yet may be waiting for the lock. */
    private fun awaitWaiting(callers: List<Caller>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!callers.all { caller -> caller.thread.stackTrace.any { it.methodName == "awaitUninterruptibly" } }) {
            check(System.nanoTime() < deadline) { "a caller did not wait" }
            Thread.sleep(1)
        }
    }
}
