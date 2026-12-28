package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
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
    "the replacement is not done after ${replacement.steps}: ${runningNodes.map { node -> node.id to node.replicas.all.map { it.range.label to it.committedMembers } }}",
)

/** Checks that all nodes hold every range with the same data and agree on who keeps it. */
internal fun SimulatedCluster.requireFullCopies(keys: Collection<Bytes>) {
    val ids = nodeIds.toSet()
    // A change of the members does not count as an applied entry, so a node can still lack one with the same indexes.
    val hasSettled = {
        runningNodes.map { it.appliedIndexes to it.replicas.cluster.appliedIndex }.toSet().size == 1 &&
            runningNodes.all { node -> node.membership.nodes.activeIds == ids && (node.replicas.all + node.replicas.cluster).all { it.committedMembers.voting == ids } }
    }
    assertTrue(loop.runUntil(30_000, hasSettled), "the nodes differ: ${runningNodes.map { listOf(it.id, it.appliedIndexes, it.membership.nodes, (it.replicas.all + it.replicas.cluster).map { replica -> replica.committedMembers }) }}")

    assertEquals(founders.size, runningNodes.size)
    for (node in runningNodes) {
        for (replica in node.replicas.all + node.replicas.cluster) {
            assertEquals(nodeIds.toSet(), replica.committedMembers.voting, "voters of ${replica.range.label} on ${node.id}")
            assertEquals(nodeIds.toSet(), replica.effectiveMembers.all, "members of ${replica.range.label} on ${node.id}")
        }
    }
    assertEquals(1, runningNodes.map(::contentsOf).toSet().size, "the nodes hold different data")
    assertEquals(emptyList(), keys - contentsOf(runningNodes.first()).map { it.key }.toSet(), "acknowledged writes are lost")
}

/** Asks nodes one after the other until a call succeeds, like a client that knows all of them. */
internal fun <T> SimulatedCluster.awaitCall(call: (SimulatedCluster.Node) -> CompletableFuture<T>): T {
    repeat(10) { attempt ->
        val node = runningNodes[attempt % runningNodes.size]
        val answer = call(node)
        loop.runUntil(9_000, answer::isDone)
        if (answer.isDone && !answer.isCompletedExceptionally) return answer.join()
        loop.runFor(100)
    }

    error("no answer in ten attempts")
}
