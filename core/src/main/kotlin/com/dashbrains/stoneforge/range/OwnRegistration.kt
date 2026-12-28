package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeList
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private const val CHECK_SECONDS = 1L

private val logger = LoggerFactory.getLogger(OwnRegistration::class.java)

/**
 * Keeps the record of this node in the list of nodes right. A founder has to add it, and any node can have
 * a new address since its last start.
 *
 * A node with a new address asks the others to store it. It cannot do so alone, because the leader answers to the
 * old address. This node takes its turn as well, for a cluster in which no other node answers.
 *
 * The checks go on forever and run on [executor]. A write that got lost on the way can still arrive and bring
 * back an old address.
 */
internal class OwnRegistration(
    private val own: ClusterNode,
    private val nodes: () -> NodeList,
    /** Stores the record from this node, through its own replica or through a node that has one. */
    private val register: (ClusterNode) -> CompletableFuture<NodeList>,
    /** Asks the node with the given ID to store the record. */
    private val askNode: (String, ClusterNode) -> CompletableFuture<NodeList>,
    /** Gets what [askNode] returned. */
    private val onNodeList: (NodeList) -> Unit,
    private val executor: RaftNodeExecutor,
) : AutoCloseable {

    @Volatile
    private var isClosed = false

    @Volatile
    private var isWaiting = false
    private var attempts = 0

    fun start() = schedule()

    override fun close() {
        isClosed = true
    }

    private fun schedule() = executor.schedule(::check, CHECK_SECONDS, TimeUnit.SECONDS)

    private fun check() {
        if (isClosed) return

        try {
            val list = nodes()
            if (!isWaiting && list[own.id]?.copy(state = own.state) != own) update(list)
        } finally {
            schedule()
        }
    }

    private fun update(list: NodeList) {
        isWaiting = true
        val others = if (list[own.id] == null) emptyList() else (list.activeIds - own.id).toList()
        val target = (others + own.id)[attempts++ % (others.size + 1)]
        val answer = if (target == own.id) register(own) else askNode(target, own)

        answer.whenComplete { newList, failure ->
            try {
                if (failure != null) logger.debug("node {} could not store its address yet", own.id, failure) else onNodeList(newList)
            } finally {
                isWaiting = false
            }
        }
    }
}
