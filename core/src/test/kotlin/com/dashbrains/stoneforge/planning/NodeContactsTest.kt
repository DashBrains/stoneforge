package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.simulation.EventLoop
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class NodeContactsTest {
    private val loop = EventLoop()
    private var others = setOf("a", "b")
    private var reachable = setOf("a")

    // The clock starts far from zero, and none of that time may count.
    private val contacts = NodeContacts({ others }, { reachable }, loop.nanoTime)

    @Test
    fun `counts from the start of this node until the other one answers`() {
        assertEquals(Duration.ZERO, contacts.outOfReachFor("b"))
        look(seconds = 3)
        assertEquals(Duration.ZERO, contacts.outOfReachFor("a"))
        assertEquals(Duration.ofSeconds(3), contacts.outOfReachFor("b"))

        reachable = setOf("b")
        look(seconds = 2)
        assertEquals(Duration.ofSeconds(2), contacts.outOfReachFor("a"))
        assertEquals(Duration.ZERO, contacts.outOfReachFor("b"))

        reachable = emptySet()
        look(seconds = 1)
        assertEquals(Duration.ofSeconds(1), contacts.outOfReachFor("b"), "the time from before the contact counts again")
    }

    /** A machine that slept for an hour would otherwise replace every other node when it wakes up. */
    @Test
    fun `the time in which this process stood still hardly counts`() {
        look(seconds = 1)
        reachable = emptySet()
        loop.runFor(3_600_000)
        contacts.look()

        assertEquals(Duration.ofSeconds(5), contacts.outOfReachFor("a"))
        assertEquals(Duration.ofSeconds(6), contacts.outOfReachFor("b"))
    }

    @Test
    fun `forgets a node that left the cluster`() {
        look(seconds = 9)
        others = setOf("a")
        look(seconds = 1)
        assertEquals(Duration.ZERO, contacts.outOfReachFor("b"))

        others = setOf("a", "b")
        look(seconds = 1)
        assertEquals(Duration.ofSeconds(1), contacts.outOfReachFor("b"))
    }

    private fun look(seconds: Int) = repeat(seconds) {
        loop.runFor(1_000)
        contacts.look()
    }
}
