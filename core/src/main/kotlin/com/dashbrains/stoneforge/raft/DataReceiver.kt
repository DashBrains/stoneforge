package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.ReceivedFile
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.message.InstallSnapshotRequest
import org.rocksdb.RocksDBException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.util.Random

private val logger = LoggerFactory.getLogger(DataReceiver::class.java)

private const val RETRY_SECONDS = 1L
private const val MAX_RETRIES = 5

/**
 * Fetches another node's data when this node is too far behind to catch up from the log. Runs on
 * the replica's executor.
 *
 * MicroRaft offers a snapshot with a marker instead of data. This class holds the offer back until
 * the data is on disk, then passes it on. The sender's data can be newer than the snapshot. That
 * is safe, because it holds only committed entries and the replay skips those already applied.
 */
internal class DataReceiver(
    private val state: AppliedState,
    private val directory: Path,
    private val random: Random,
    private val currentTerm: () -> Int,
    private val send: (target: String, message: ReplicaMessage) -> Unit,
    private val runAfterSeconds: (seconds: Long, task: () -> Unit) -> Unit,
    private val passOn: (InstallSnapshotRequest) -> Unit,
) : AutoCloseable {

    private val models = DefaultRaftModelFactory()
    private var transfer: Transfer? = null

    /** The last data given to MicroRaft, which may not have installed it yet. */
    private var handedOver: SnapshotContent.ReceivedData? = null

    /** Handles the message that would carry the snapshot's content. MicroRaft repeats it until it is answered. */
    fun onOffer(offer: InstallSnapshotRequest) {
        // MicroRaft rejects an offer from an earlier term, and tells its sender about the new one.
        if (offer.term < currentTerm() || offer.snapshotIndex <= state.appliedIndex) return passOn(offer)

        handedOver?.let { if (it.appliedIndex >= offer.snapshotIndex) return passOn(offer.with(it)) }

        val current = transfer
        when {
            current == null -> start(offer)
            offer.term > current.offer.term && offer.sender.nodeId != current.source -> {
                abandon(current)
                start(offer)
            }
            offer.term >= current.offer.term && offer.snapshotIndex >= current.offer.snapshotIndex -> current.offer = offer
        }
    }

    fun onData(sender: String, data: ReplicaMessage.Data) {
        val current = transfer?.takeIf { it.source == sender && it.id == data.transferId && it.nextKey == data.start } ?: return

        // A sender that restarted can answer a late copy of the first request with newer data.
        if (current.file != null && data.appliedIndex != current.appliedIndex) return abandon(current)

        try {
            val file = current.file ?: ReceivedFile(directory.resolve(current.fileName)).also { current.file = it }
            current.appliedIndex = data.appliedIndex
            current.retries = 0
            // The file goes into the store as it is, so a foreign key would replace data of another range.
            if (data.part.entries.any { it.key !in state.range }) throw IOException("the data holds a key of another range")

            file.append(data.part.entries)

            if (data.part.nextKey == null) {
                file.finish()
                finish(current, SnapshotContent.ReceivedData(data.appliedIndex, current.fileName.takeUnless { file.isEmpty }))
            } else {
                current.nextKey = data.part.nextKey
                request(current)
            }
        } catch (failure: RocksDBException) {
            // For example a full disk. The node keeps its old data and stays behind until a later attempt works.
            logger.warn("could not store the data of range {} received from {}", state.range.id, sender, failure)
            abandon(current)
        } catch (failure: IOException) {
            logger.warn("could not store the data of range {} received from {}", state.range.id, sender, failure)
            abandon(current)
        }
    }

    fun onExpired(sender: String, expired: ReplicaMessage.DataExpired) {
        transfer?.takeIf { it.source == sender && it.id == expired.transferId }?.let(::abandon)
    }

    override fun close() {
        transfer?.let(::abandon)
    }

    private fun start(offer: InstallSnapshotRequest) {
        // MicroRaft may still be about to install the data handed over last.
        ReceivedFile.deleteOthers(directory, state.range, keep = handedOver?.fileName)

        // Random, because a restarted node must not reuse the number of a transfer that is still running.
        val id = random.nextLong()
        val started = Transfer(id, ReceivedFile.nameOf(state.range, id), offer.sender.nodeId, offer)
        transfer = started
        logger.info("fetching data of range {} from {} for the snapshot at {}", state.range.id, started.source, offer.snapshotIndex)
        request(started)
        retryUntilDone(started)
    }

    private fun request(current: Transfer) =
        send(current.source, ReplicaMessage.DataRequest(current.id, current.nextKey))

    private fun retryUntilDone(current: Transfer): Unit = runAfterSeconds(RETRY_SECONDS) {
        if (transfer !== current) return@runAfterSeconds

        if (current.retries++ == MAX_RETRIES) {
            logger.warn("{} stopped sending data of range {}", current.source, state.range.id)
            abandon(current)
        } else {
            if (current.retries > 1) request(current)
            retryUntilDone(current)
        }
    }

    private fun finish(current: Transfer, received: SnapshotContent.ReceivedData) {
        transfer = null
        handedOver = received
        logger.info("received data of range {} as of entry {} from {}", state.range.id, received.appliedIndex, current.source)

        onOffer(current.offer)
    }

    /** Gives up. MicroRaft's next offer, which may come from another leader, starts a new transfer. */
    private fun abandon(current: Transfer) {
        transfer = null
        current.file?.discard()
    }

    private fun InstallSnapshotRequest.with(content: SnapshotContent): InstallSnapshotRequest {
        val chunk = models.createSnapshotChunkBuilder()
            .setIndex(snapshotIndex)
            .setTerm(snapshotTerm)
            .setOperation(content)
            .setSnapshotChunkIndex(0)
            .setSnapshotChunkCount(1)
            .setGroupMembersView(groupMembersView)
            .build()

        return models.createInstallSnapshotRequestBuilder()
            .setGroupId(groupId)
            .setSender(sender)
            .setTerm(term)
            .setSenderLeader(isSenderLeader)
            .setSnapshotTerm(snapshotTerm)
            .setSnapshotIndex(snapshotIndex)
            .setTotalSnapshotChunkCount(totalSnapshotChunkCount)
            .setSnapshotChunk(chunk)
            .setSnapshottedMembers(snapshottedMembers)
            .setGroupMembersView(groupMembersView)
            .setQuerySequenceNumber(querySequenceNumber)
            .setFlowControlSequenceNumber(flowControlSequenceNumber)
            .build()
    }

    private class Transfer(val id: Long, val fileName: String, val source: String, var offer: InstallSnapshotRequest) {
        var nextKey = Bytes.EMPTY
        var file: ReceivedFile? = null
        var appliedIndex = 0L
        var retries = 0
    }
}
