package com.dashbrains.stoneforge

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Keeps the thread of the range of [key] busy until [unblock]. Callbacks attached to a call of that
 * range in the meantime are sure to run on its thread. A callback attached after the call is done
 * would run on the calling thread instead.
 */
internal fun StoneforgeNode.keepBusy(key: Bytes, unblock: CountDownLatch) {
    val isBusy = CountDownLatch(1)
    val testThread = Thread.currentThread()

    while (!isBusy.await(10, TimeUnit.MILLISECONDS)) {
        get(key).thenRun {
            if (Thread.currentThread() === testThread) return@thenRun

            isBusy.countDown()
            unblock.await(30, TimeUnit.SECONDS)
        }
    }
}

/** Closes the node in a callback of a write to [key] and returns how that failed, or `null` if it did not. */
internal fun StoneforgeNode.closeInCallback(key: Bytes): Throwable? {
    val unblock = CountDownLatch(1)
    keepBusy(key, unblock)
    val failure = put(key, Bytes.EMPTY).thenRun { close() }.handle { _, failure -> failure?.cause }
    unblock.countDown()

    return failure.get(10, TimeUnit.SECONDS)
}
