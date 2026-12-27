package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.StateView
import java.util.Random

private const val IDLE_CHECK_SECONDS = 10L

/** Serves this node's data to nodes that fell too far behind. Runs on the replica's executor. */
internal class DataSender(
    private val state: AppliedState,
    private val maxPartBytes: Int,
    private val random: Random,
    private val send: (target: String, message: ReplicaMessage) -> Unit,
    private val runAfterSeconds: (seconds: Long, task: () -> Unit) -> Unit,
) : AutoCloseable {

    private val transfers = mutableMapOf<String, Transfer>()

    fun onRequest(requester: String, request: ReplicaMessage.DataRequest) {
        val known = transfers[requester]?.takeIf { it.id == request.transferId }
        if (known == null && request.start != Bytes.EMPTY) {
            return send(requester, ReplicaMessage.DataExpired(request.transferId))
        }

        val transfer = known ?: start(requester, request) ?: return send(requester, ReplicaMessage.DataExpired(request.transferId))
        transfer.isIdle = false

        val part = transfer.view.read(request.start, maxPartBytes)
        send(requester, ReplicaMessage.Data(transfer.id, transfer.viewId, request.start, part))
    }

    override fun close() {
        transfers.values.forEach { it.view.close() }
        transfers.clear()
    }

    /** Returns `null` if this node cannot tell the state of all keys that the [requester] needs. */
    private fun start(requester: String, request: ReplicaMessage.DataRequest): Transfer? {
        transfers.remove(requester)?.view?.close()

        val transfer = Transfer(request.transferId, state.openView(request.end, request.onlyFirstRange) ?: return null, viewId = random.nextLong())
        transfers[requester] = transfer
        closeWhenIdle(requester, transfer)

        return transfer
    }

    /** An open view stops RocksDB from freeing replaced data, so it must not outlive its requester. */
    private fun closeWhenIdle(requester: String, transfer: Transfer): Unit = runAfterSeconds(IDLE_CHECK_SECONDS) {
        if (transfers[requester] !== transfer) return@runAfterSeconds

        if (transfer.isIdle) {
            transfers.remove(requester)
            transfer.view.close()
        } else {
            transfer.isIdle = true
            closeWhenIdle(requester, transfer)
        }
    }

    private class Transfer(val id: Long, val view: StateView, val viewId: Long) {
        var isIdle = false
    }
}
