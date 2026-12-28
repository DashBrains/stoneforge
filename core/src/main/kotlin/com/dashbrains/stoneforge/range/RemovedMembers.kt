package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaId
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException

private val logger = LoggerFactory.getLogger(RemovedMembers::class.java)

/**
 * Whether [replica] left the range for good, by what one node has reported. A list from before the replica joined does not name it either,
 * so only one from its number on counts. Nothing ever adds the same replica again.
 */
internal fun RangeHolding.proveRemovalOf(replica: ReplicaId): Boolean = membersIndex >= replica.number && replica !in members.all

/**
 * Deletes the replicas of this node that are no longer members of their ranges. The other nodes never tell a removed member so by
 * Raft, but they report the members of each range. Without such a report, a replica stays forever, because
 * the others may only be out of reach.
 *
 * It first sends the waiting calls to other nodes, then ends Raft for the range, and then deletes the data in one step. Until that
 * is over, the node creates no replica of these keys, and it does not let go of the database. If the deletion fails, the data can
 * still be there, so the node creates none until its next start either.
 */
internal class RemovedMembers(
    private val nodeId: String,
    private val locations: RangeLocations,
    /** Takes a replica that has stopped out of the table. Returns `false` if the node is stopping, which must leave the disk alone. */
    private val takeOut: (Replica) -> Boolean,
    /** Runs if the database cannot delete a replica. */
    private val onFailure: (Throwable) -> Unit,
) {
    private val leaving = ConcurrentHashMap<Replica, CompletableFuture<Unit>>()

    /** The replicas on their way out. Their data can still be on the disk. */
    val replicas: Set<Replica> get() = leaving.keys

    /** Starts to delete those of [replicas] that are no longer members. It never waits for them. */
    fun retire(replicas: List<Replica>) {
        for (replica in replicas) {
            val holding = locations[replica.range.id] ?: continue
            if (!replica.hasStarted || leaving.containsKey(replica) || !holding.proveRemovalOf(replica.id)) continue

            logger.info("node {} deletes its replica {} of range {}, which left the range by entry {}", nodeId, replica.id, replica.range.label, holding.membersIndex)
            retire(replica)
        }
    }

    private fun retire(replica: Replica) {
        val finished = CompletableFuture<Unit>()
        leaving[replica] = finished

        leave(replica)
            .thenCompose { replica.stop() }
            .thenCompose { if (takeOut(replica)) replica.delete() else CompletableFuture.completedFuture(Unit) }
            .whenComplete { _, failure ->
                if (failure == null) leaving -= replica else onFailure(failure)
                finished.complete(Unit)
            }
    }

    /** A node that stops ends the calls by itself. */
    private fun leave(replica: Replica): CompletableFuture<Unit> = try {
        replica.leave()
    } catch (_: RejectedExecutionException) {
        CompletableFuture.completedFuture(Unit)
    }

    /** Completes once this class no longer uses the database. The caller has made sure that nothing new begins. */
    fun awaitIdle(): CompletableFuture<Unit> = CompletableFuture.allOf(*leaving.values.toTypedArray()).thenApply { }
}
