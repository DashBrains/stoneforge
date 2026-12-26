package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.put
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Makes calls on nodes that do not lead, or stop leading in the middle of a call. */
class AnyNodeTest {

    @TempDir
    lateinit var directory: Path

    private val key = Bytes.ofUtf8("key")
    private val old = Bytes.ofUtf8("old")
    private val new = Bytes.ofUtf8("new")

    @Test
    fun `calls on the other nodes wait for a new leader`() = withCluster { cluster ->
        cluster.await(cluster.awaitLeader().replica.put(key, old))
        cluster.crash(cluster.awaitLeader().id)
        val (first, second) = cluster.runningNodes

        val write = first.replica.put(key, new)
        assertEquals(WriteResult.Applied, cluster.await(write))
        assertEquals(new, cluster.await(second.replica.get(key)))
    }

    /** The old leader has both writes in its log. Another node could still find them there and commit them. */
    @Test
    fun `a leader that steps down leaves its writes in doubt`() = withCluster(nodeCount = 5) { cluster ->
        val leader = cluster.awaitLeader()
        val follower = cluster.runningNodes.first { it != leader }
        cluster.isolate(setOf(leader.id, follower.id))

        val writes = listOf(leader, follower).map { it.replica.put(key, new) }
        cluster.loop.runFor(8_100)

        for (write in writes) assertIs<StoreException.OutcomeUnknown>(failureOf(write))
    }

    @Test
    fun `a node that lost the majority shows old data only to those who accept it`() = withCluster { cluster ->
        cluster.await(cluster.awaitLeader().replica.put(key, old))
        cluster.loop.runFor(2_000)
        val oldLeader = cluster.awaitLeader()
        cluster.isolate(setOf(oldLeader.id))
        assertEquals(true, cluster.loop.runUntil(10_000) { cluster.lastLeader != oldLeader }, "no other node took over")
        cluster.await(cluster.awaitLeader().replica.put(key, new))

        val reads = Consistency.entries.associateWith { oldLeader.replica.get(key, it) }
        cluster.loop.runFor(8_100)
        assertEquals(old, reads.getValue(Consistency.EVENTUAL).getNow(null))
        assertEquals(old, reads.getValue(Consistency.BEST_EFFORT).getNow(null))
        assertIs<StoreException.Unavailable>(failureOf(reads.getValue(Consistency.STRONG)))

        cluster.heal()
        assertEquals(new, cluster.await(oldLeader.replica.get(key)))
    }

    /**
     * The other nodes stop hearing from the leader and elect a new one. The old leader still receives
     * their late answers from before, so for a while it has no reason to doubt that it leads.
     */
    @Test
    fun `a leader that does not know it was replaced answers no strong read`() = withCluster(nodeCount = 5) { cluster ->
        cluster.await(cluster.awaitLeader().replica.put(key, old))
        val oldLeader = cluster.awaitLeader()
        val follower = cluster.runningNodes.first { it != oldLeader }
        val oldSide = setOf(oldLeader.id, follower.id)
        val lateAnswerMillis = 2_500L
        cluster.extraDelayMillis = { from, to -> if (to == oldLeader.id && from !in oldSide) lateAnswerMillis else 0 }
        cluster.loop.runFor(5_000)
        assertEquals(oldLeader, cluster.lastLeader)

        cluster.extraDelayMillis = { from, to ->
            when {
                (from in oldSide) == (to in oldSide) -> 0
                to == oldLeader.id -> lateAnswerMillis
                else -> null
            }
        }
        assertEquals(true, cluster.loop.runUntil(10_000) { cluster.lastLeader != oldLeader }, "no other node took over")
        cluster.await(cluster.awaitLeader().replica.put(key, new))

        val reads = listOf(oldLeader, follower).map { it.replica.get(key) }
        cluster.loop.runFor(8_100)
        for (read in reads) assertIs<StoreException.Unavailable>(failureOf(read))
    }

    /** The leader named an entry for the first read before it logged the write. That entry is too old for the second read. */
    @Test
    fun `a read does not use an answer that was already on its way`() = withCluster { cluster ->
        cluster.await(cluster.awaitLeader().replica.put(key, old))
        val leader = cluster.awaitLeader()
        val follower = cluster.runningNodes.first { it != leader }
        cluster.loop.runFor(2_000)
        cluster.extraDelayMillis = { from, to -> if (from == leader.id && to == follower.id) 500 else 0 }

        val early = follower.replica.get(key)
        cluster.loop.runFor(100)
        cluster.await(leader.replica.put(key, new))
        val late = follower.replica.get(key)

        assertEquals(false, early.isDone, "the first read ended before the second began")
        assertEquals(new, cluster.await(late))
    }

    private fun failureOf(call: CompletableFuture<*>): Throwable? = call.handle { _, failure -> failure }.getNow(null)

    private fun withCluster(nodeCount: Int = 3, test: (SimulatedCluster) -> Unit) = SimulatedCluster(seed = 1, directory, nodeCount).use(test)
}
