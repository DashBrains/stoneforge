package com.dashbrains.stoneforge.planning

import java.time.Duration

/**
 * The longest time between two looks that counts. If the process was frozen for longer, the other nodes had no chance to answer, so
 * that time says nothing about them.
 */
private val LONGEST_GAP = Duration.ofSeconds(5)

/**
 * Notes for how long each other node has been out of reach. Every node does this all the time, so a node that begins to plan already
 * knows it. After its own start, a node counts from zero.
 */
internal class NodeContacts(
    /** The other nodes that belong to the cluster. */
    private val others: () -> Set<String>,
    /** The nodes that accept messages from this one, and whose messages it accepts. */
    private val reachable: () -> Set<String>,
    /** A clock that never steps back. */
    private val nanoTime: () -> Long,
) {
    private val outOfReach = mutableMapOf<String, Duration>()
    private var lastLook = nanoTime()

    /** Call this about once a second. */
    fun look() {
        val now = nanoTime()
        val gap = minOf(Duration.ofNanos(now - lastLook), LONGEST_GAP)
        val connected = reachable()
        val known = others()
        lastLook = now

        outOfReach.keys.retainAll(known)
        for (id in known) outOfReach[id] = if (id in connected) Duration.ZERO else (outOfReach[id] ?: Duration.ZERO) + gap
    }

    /** Is zero for a node that answered at the last look. */
    fun outOfReachFor(nodeId: String): Duration = outOfReach[nodeId] ?: Duration.ZERO
}
