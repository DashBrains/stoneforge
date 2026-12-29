package com.dashbrains.stoneforge.simulation

import io.microraft.executor.RaftNodeExecutor
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.PriorityQueue
import java.util.concurrent.TimeUnit

/** Runs every event of a simulated cluster on one thread, in the order of a virtual clock. */
internal class EventLoop {

    private class Event(val timeMillis: Long, val sequence: Long, val action: () -> Unit)

    private val events = PriorityQueue(compareBy(Event::timeMillis, Event::sequence))
    private var nextSequence = 0L
    private var nextHistoryStep = 0L

    var nowMillis = 1_000_000L
        private set

    val clock: Clock = object : Clock() {
        override fun instant(): Instant = Instant.ofEpochMilli(nowMillis)
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }

    val nanoTime: () -> Long = { TimeUnit.MILLISECONDS.toNanos(nowMillis) }

    /** Runs the tasks of something that needs no whole simulated node. */
    val executor = object : RaftNodeExecutor {
        override fun execute(task: Runnable) = after(0, task::run)
        override fun submit(task: Runnable) = after(0, task::run)
        override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = after(timeUnit.toMillis(delay), task::run)
    }

    /** Puts client calls and automatic split proposals in the same history order. */
    fun historyStep(): Long = nextHistoryStep++

    fun after(delayMillis: Long, action: () -> Unit) {
        events += Event(nowMillis + delayMillis, nextSequence++, action)
    }

    fun runFor(durationMillis: Long) {
        val end = nowMillis + durationMillis
        runWhile { (events.peek()?.timeMillis ?: Long.MAX_VALUE) <= end }
        nowMillis = end
    }

    /** Runs until [condition] holds. Returns false if that takes longer than [limitMillis] of virtual time. */
    fun runUntil(limitMillis: Long, condition: () -> Boolean): Boolean {
        val end = nowMillis + limitMillis
        runWhile { !condition() && (events.peek()?.timeMillis ?: Long.MAX_VALUE) <= end }

        return condition()
    }

    private fun runWhile(proceed: () -> Boolean) {
        while (proceed()) {
            val event = events.poll() ?: return
            nowMillis = event.timeMillis
            event.action()
        }
    }
}
