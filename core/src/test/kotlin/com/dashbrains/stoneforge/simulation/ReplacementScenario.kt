package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.KeyRange
import java.util.concurrent.CompletableFuture
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** One key for each half of the three ranges that [splitAndFill] leaves. */
private val KEYS = listOf("a", "b", "h", "j", "p", "z").map(Bytes::ofUtf8)
private val VALUE = Bytes.ofUtf8("value")

/** Leaves three ranges whose logs no longer start at their first entry, and returns the keys that they hold. */
internal fun SimulatedCluster.splitAndFill(): List<Bytes> {
    for (key in KEYS) store(key)
    for (key in listOf("g", "m")) await(awaitLeader().store.split(Bytes.ofUtf8(key)))
    val node = awaitLeader()
    // All at once, so that they share the syncs of the disk. Each is an entry of its own in the log.
    val writes = KEYS.filterIndexed { index, _ -> index % 2 == 0 }.flatMap { key -> List(30) { node.store.put(key, VALUE) } }
    for (write in writes) assertEquals(WriteResult.Applied, await(write))

    return KEYS
}

/** Writes the key through any node and repeats that until it is acknowledged. */
internal fun SimulatedCluster.store(key: Bytes) = assertEquals(WriteResult.Applied, awaitCall { it.store.put(key, VALUE) })

/** Destroys the node that leads the first range. */
internal fun SimulatedCluster.loseLeader(): String = awaitLeader().id.also(::lose)

internal fun SimulatedCluster.replace(old: String, new: String) = SimulatedReplacement(this, old, new).also { it.start() }

internal fun SimulatedCluster.finish(replacement: SimulatedReplacement) = assertTrue(
    loop.runUntil(120_000) { replacement.isDone },
    "the replacement is not done after ${replacement.steps}, ${replacement.progress.takeLast(5)}: ${runningNodes.map { node -> node.id to node.held.map { it.range.label to it.committedMembers } }}",
)

/**
 * Checks that every range has all its voters, that they hold the same data, and that no node keeps a range in
 * which it has no vote. The ranges have to hold every key together, and the [keys] must not be lost.
 */
internal fun SimulatedCluster.requireFullCopies(keys: Collection<Bytes>) {
    val ids = nodeIds.toSet()
    // A change of the members does not count as an applied entry, so a node can still lack one with the same indexes.
    val hasSettled = {
        runningNodes.map { it.id }.toSet() == ids && runningNodes.all { it.membership.nodes.activeIds == ids } &&
            finalReplicas().values.all { it.isComplete(voterCount = minOf(copies, founders.size)) }
    }
    assertTrue(loop.runUntil(30_000, hasSettled), "the ranges are not complete: ${finalReplicas()}, ${runningNodes.map { it.id to it.membership.nodes }}")

    val replicas = finalReplicas()
    val ranges = (replicas.keys - KeyRange.CLUSTER).sortedBy { it.start }
    assertEquals(listOf<Bytes?>(Bytes.EMPTY) + ranges.map { it.end }, ranges.map { it.start } + null, "the ranges have a gap")
    for ((range, copies) in replicas) assertEquals(1, copies.map { it.entries }.toSet().size, "the nodes hold different data of ${range.label}")
    for (node in runningNodes) {
        assertEquals(node.replicas.ranges.flatMap { replicas.getValue(it).first().entries }, contentsOf(node), "${node.id} holds data outside its ranges")
    }
    assertEquals(emptyList(), keys - runningNodes.flatMap(::contentsOf).map { it.key }.toSet(), "acknowledged writes are lost")
}

/** Asks nodes one after the other until a call succeeds, like a client that knows all of them. */
internal fun <T> SimulatedCluster.awaitCall(call: (SimulatedNode) -> CompletableFuture<T>): T {
    repeat(10) { attempt ->
        val node = runningNodes[attempt % runningNodes.size]
        val answer = call(node)
        loop.runUntil(9_000, answer::isDone)
        if (answer.isDone && !answer.isCompletedExceptionally) return answer.join()
        loop.runFor(100)
    }

    error("no answer in ten attempts")
}
