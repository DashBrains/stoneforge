package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger(LeavingNodes::class.java)

/** Finishes recorded removals on the upkeep executor of the leader of the cluster range. */
internal class LeavingNodes(
    private val copies: Int,
    private val leadingTerm: () -> Int?,
    private val nodes: () -> NodeList,
    private val ranges: () -> List<RangeHolding>,
    private val advance: (Long, Removal) -> CompletableFuture<MembersStep>,
    private val remove: (String) -> CompletableFuture<NodeList>,
    private val executor: RaftNodeExecutor,
) : AutoCloseable {
    @Volatile
    private var closed = false
    private val proofs = mutableMapOf<String, Proof>()

    fun start() = schedule()

    override fun close() {
        closed = true
    }

    private fun schedule() {
        if (!closed) executor.schedule(::tick, 1, TimeUnit.SECONDS)
    }

    private fun tick() {
        if (closed) return

        try {
            check()
        } finally {
            schedule()
        }
    }

    private fun check() {
        val term = leadingTerm()
        val list = nodes()
        proofs.entries.removeIf { (id, proof) -> proof.term != term || list[id]?.state != NodeState.LEAVING }
        if (term != null) {
            val known = ranges()
            for ((id, record) in list.nodes) {
                if (record.state != NodeState.LEAVING) continue
                if (!known.all { it.isCompleteWithout(id, copies) }) {
                    proofs.remove(id)
                    continue
                }

                proofs.getOrPut(id) { Proof(id, term) }.check(known)
            }
        }
    }

    private inner class Proof(val id: String, val term: Int) {
        private val finished = mutableMapOf<Long, KeyRange>()
        private var checking = false

        fun check(known: List<RangeHolding>) {
            if (checking) return

            val unconfirmed = known.asSequence().map(RangeHolding::range).filter { it.id !in finished }.iterator()
            checking = true
            next(unconfirmed)
        }

        private fun next(unconfirmed: Iterator<KeyRange>) {
            if (!stillLeading()) {
                proofs.remove(id, this)
                return
            }
            if (!unconfirmed.hasNext()) {
                if (coversCluster(finished.values)) complete() else checking = false
                return
            }

            val range = unconfirmed.next()
            advance(range.id, Removal(id, isLost = false)).whenComplete { step, _ ->
                executor.execute {
                    if (step is MembersStep.Done) {
                        finished[range.id] = range.copy(end = step.end)
                        next(unconfirmed)
                    } else {
                        checking = false
                    }
                }
            }
        }

        private fun complete() {
            remove(id).whenComplete { _, failure ->
                executor.execute {
                    if (failure == null) logger.info("removed {} from the list of nodes", id)
                    checking = false
                }
            }
        }

        private fun stillLeading(): Boolean = !closed && proofs[id] === this && leadingTerm() == term
    }
}

/**
 * A replacement takes the old voter away before the new one votes. Until then the range cannot lose another node, so
 * the removal must not look finished.
 */
internal fun RangeHolding.isCompleteWithout(nodeId: String, copies: Int): Boolean =
    nodeId !in members.nodeIds && members.voting.size >= copies

/** Uses the ends from the leaders, because a split can leave a gap in the reports. */
internal fun coversCluster(ranges: Collection<KeyRange>): Boolean {
    if (ranges.none(KeyRange::isCluster)) return false

    var next = Bytes.EMPTY
    for (range in ranges.filterNot(KeyRange::isCluster).sortedBy(KeyRange::start)) {
        if (range.start > next) return false
        val end = range.end ?: return true
        if (end > next) next = end
    }

    return false
}
