package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.DataScope
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.ReceivedFile
import com.dashbrains.stoneforge.storage.ReceivedRange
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
 *
 * A node that has just become a member asks for the data without an offer. See [fetchFirst].
 */
internal class DataReceiver(
    private val nodeId: String,
    private val state: AppliedState,
    private val directory: Path,
    private val random: Random,
    private val currentTerm: () -> Int,
    private val send: (target: String, message: ReplicaMessage) -> Unit,
    private val runAfterSeconds: (seconds: Long, task: () -> Unit) -> Unit,
    private val passOn: (InstallSnapshotRequest) -> Unit,
    /** Gets the data that [fetchFirst] asked for. */
    private val install: (FirstData) -> Unit,
) : AutoCloseable {

    private val models = DefaultRaftModelFactory()
    private var transfer: Transfer? = null

    /** The last data given to MicroRaft, which may not have installed it yet. */
    private var handedOver: SnapshotContent.ReceivedData? = null

    /** The nodes that could not help since the last transfer that worked. Their data was missing or too old, or they went silent. */
    private val unableSources = mutableSetOf<String>()

    /**
     * Whether no voter could send everything that this node had. The range was cut, and the upper part has moved to other nodes. This
     * node then accepts less, and gives up the keys that are missing. It can, because a node only leaves a
     * range once the others have the data. If this node is a member of the upper range, it gets that from there.
     */
    private var acceptsLess = false

    /**
     * Asks the [leader] for the first data of this range, unless that is on its way already. The caller repeats this
     * until the data is there, and keeps the messages of the leader from MicroRaft meanwhile.
     *
     * This node may have opened the range as it is after a split. The log can start before that split, and it
     * holds writes that this node could not apply, because some of their keys lie outside. The data comes without
     * the ranges that the leader has cut off, because this node gets each of them in the same way.
     */
    fun fetchFirst(leader: String) {
        if (transfer == null) start(leader, offer = null)
    }

    /** Handles the message that would carry the snapshot's content. MicroRaft repeats it until it is answered. */
    fun onOffer(offer: InstallSnapshotRequest) {
        // MicroRaft rejects an offer from an earlier term, and tells its sender about the new one.
        if (offer.term < currentTerm() || offer.snapshotIndex <= state.appliedIndex) return passOn(offer)

        handedOver?.let { if (it.appliedIndex >= offer.snapshotIndex) return passOn(offer.with(it)) }

        val current = transfer ?: return start(sourceFor(offer), offer)
        val known = current.offer ?: return
        when {
            offer.term > known.term && offer.sender.nodeId != current.source -> {
                abandon(current)
                start(sourceFor(offer), offer)
            }
            offer.term >= known.term && offer.snapshotIndex >= known.snapshotIndex -> current.offer = offer
        }
    }

    fun onData(sender: String, data: ReplicaMessage.Data) {
        val current = transfer?.takeIf { it.source == sender && it.id == data.transferId && it.nextKey == data.start } ?: return

        val isFromOtherView = current.viewId.let { it != null && it != data.viewId }
        val hasCaughtUp = current.offer.let { it != null && it.snapshotIndex <= state.appliedIndex }
        if (isFromOtherView || hasCaughtUp) return abandon(current)

        current.viewId = data.viewId

        try {
            requireInside(current, data)
            current.retries = 0
            pieceFor(current, data).file.append(data.part.entries)

            if (data.part.nextKey == null) {
                current.pieces.last().file.finish()
                val offer = current.offer
                if (offer == null) finishFirst(current, data.part.viewEnd) else finish(current, offer, data.part.viewEnd)
            } else {
                current.nextKey = data.part.nextKey
                request(current)
            }
        } catch (failure: RocksDBException) {
            // For example a full disk. The node keeps its old data and stays behind until a later attempt works.
            logger.warn("could not store the data of range {} received from {}", state.range.label, sender, failure)
            abandon(current)
        } catch (failure: IOException) {
            logger.warn("could not store the data of range {} received from {}", state.range.label, sender, failure)
            abandon(current)
        }
    }

    /** The files go into the store as they are, so a foreign key would replace data of another range. */
    private fun requireInside(current: Transfer, data: ReplicaMessage.Data) {
        val start = maxOf(data.start, current.range.start)
        val next = data.part.nextKey
        if (next != null && (next <= start || !KeyRange.isBefore(next, current.range.end))) {
            throw IOException("the data ends outside the requested interval")
        }
        val end = next ?: if (current.scope == DataScope.ALL) current.range.end else data.part.viewEnd
        val isInside = data.part.entries.all { it.key >= start && KeyRange.isBefore(it.key, end) }
        val isOwn = data.part.rangeId == current.range.id || !current.isFirst && current.pieces.isNotEmpty()
        val isEndInside = end == current.range.end || end != null && end > current.range.start && KeyRange.isBefore(end, current.range.end)

        if (!isInside || !isOwn || !isEndInside) throw IOException("the data does not belong to the range")
        // A leader has applied at least the entry that began its term.
        if (data.part.appliedIndex == 0L) throw IOException("the sender has no data itself")
    }

    /** Returns the piece that the [data] continues, which is a new one where the next range starts. */
    private fun pieceFor(current: Transfer, data: ReplicaMessage.Data): Piece {
        val newest = current.pieces.lastOrNull()
        if (newest?.rangeId == data.part.rangeId) return newest

        newest?.file?.finish()
        val fileName = ReceivedFile.nameOf(current.range, current.id, current.pieces.size)

        return Piece(data.part.rangeId, data.start, data.part.appliedIndex, data.part.firstMembers, fileName, ReceivedFile(directory.resolve(fileName)))
            .also(current.pieces::add)
    }

    fun onExpired(sender: String, expired: ReplicaMessage.DataExpired) {
        val current = transfer?.takeIf { it.source == sender && it.id == expired.transferId } ?: return

        unableSources += sender
        abandon(current)
    }

    override fun close() {
        transfer?.let(::abandon)
    }

    private fun start(source: String, offer: InstallSnapshotRequest?) {
        // MicroRaft may still be about to install the data handed over last.
        ReceivedFile.deleteOthers(directory, state.range, keep = handedOver?.fileNames.orEmpty())

        // Random, because a restarted node must not reuse the number of a transfer that is still running.
        val id = random.nextLong()
        val scope = if (offer == null) DataScope.ONLY_RANGE else if (acceptsLess) DataScope.WHAT_IS_HELD else DataScope.ALL
        val started = Transfer(id, state.range, source, scope, offer)
        transfer = started
        logger.info("fetching data of range {} from {} for {}", state.range.label, source, offer?.let { "the snapshot at ${it.snapshotIndex}" } ?: "the first time")
        request(started)
        retryUntilDone(started)
    }

    /**
     * Returns the leader, or the next voter if that one could not help. The data of every voter holds only
     * committed entries, and [onOffer] checks that it is new enough.
     *
     * A leader that replaced another node may still lack a range that was cut off this one. That range
     * can depend on this node to elect a leader, and nobody would get its data if this node only waited.
     */
    private fun sourceFor(offer: InstallSnapshotRequest): String {
        val leader = offer.sender.nodeId
        val sources = listOf(leader) + offer.groupMembersView.votingMembers.map { it.nodeId }.filter { it != leader && it != nodeId }

        return sources.firstOrNull { it !in unableSources } ?: leader.also {
            unableSources.clear()
            acceptsLess = true
        }
    }

    private fun request(current: Transfer) =
        send(current.source, ReplicaMessage.DataRequest(current.id, current.nextKey, current.range.end, current.scope))

    private fun retryUntilDone(current: Transfer): Unit = runAfterSeconds(RETRY_SECONDS) {
        if (transfer !== current) return@runAfterSeconds

        if (current.retries++ == MAX_RETRIES) {
            logger.warn("{} stopped sending data of range {}", current.source, state.range.label)
            unableSources += current.source
            abandon(current)
        } else {
            if (current.retries > 1) request(current)
            retryUntilDone(current)
        }
    }

    private fun finishFirst(current: Transfer, end: Bytes?) {
        val piece = current.pieces.single()
        transfer = null
        unableSources.clear()
        logger.info("received the first data of range {} as of entry {} from {}", state.range.label, piece.appliedIndex, current.source)

        install(FirstData(piece.appliedIndex, piece.storedFileName, end))
    }

    private fun finish(current: Transfer, latest: InstallSnapshotRequest, end: Bytes?) {
        val own = current.pieces.first()
        val following = current.pieces.drop(1).map { it.toReceivedRange() }
        val received = SnapshotContent.ReceivedData(own.appliedIndex, own.storedFileName, following, cutAt = end.takeIf { it != current.range.end })
        transfer = null
        handedOver = received
        when {
            received.appliedIndex >= latest.snapshotIndex -> {
                unableSources.clear()
                acceptsLess = false
            }
            // Unlike the leader, this one may stay behind, so the next request goes to another voter.
            current.source != latest.sender.nodeId -> unableSources += current.source
        }
        logger.info("received data of range {} as of entry {} from {}", state.range.label, received.appliedIndex, current.source)

        onOffer(latest)
    }

    /** Gives up. MicroRaft's next offer, which may come from another leader, starts a new transfer. */
    private fun abandon(current: Transfer) {
        transfer = null

        for (piece in current.pieces) {
            try {
                piece.file.discard()
            } catch (failure: IOException) {
                logger.warn("could not delete a received file of range {}, the next transfer tries again", state.range.label, failure)
            }
        }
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

    /** The [range] is what this node had when the transfer began. Without an [offer], it brings the first data of a new member. */
    private class Transfer(val id: Long, val range: KeyRange, val source: String, val scope: DataScope, var offer: InstallSnapshotRequest?) {
        val isFirst = offer == null
        var nextKey = Bytes.EMPTY

        /** Which view of its data the source sends. Parts of two views do not fit together. Unknown until the first part arrives. */
        var viewId: Long? = null
        var retries = 0

        /** The data of the range itself, and then of the ranges that the source has cut off it. */
        val pieces = mutableListOf<Piece>()
    }

    private class Piece(
        val rangeId: Long,
        val start: Bytes,
        val appliedIndex: Long,
        val firstMembers: GroupMembers?,
        private val fileName: String,
        val file: ReceivedFile,
    ) {
        val storedFileName: String? get() = fileName.takeUnless { file.isEmpty }

        fun toReceivedRange() = ReceivedRange(rangeId, start, appliedIndex, storedFileName, firstMembers)
    }
}
