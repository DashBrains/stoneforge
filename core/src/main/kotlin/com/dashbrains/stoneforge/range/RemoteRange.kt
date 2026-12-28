package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.entrySize
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.ChangeResult
import com.dashbrains.stoneforge.raft.LeaderCalls
import com.dashbrains.stoneforge.raft.LogOperation
import com.dashbrains.stoneforge.raft.MAX_REMOTE_READ_KEYS
import com.dashbrains.stoneforge.raft.PendingCalls
import com.dashbrains.stoneforge.raft.RangeRead
import com.dashbrains.stoneforge.raft.RangeReadResult
import com.dashbrains.stoneforge.raft.RangeStore
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.newRangeId
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.OutsideRangeException
import java.util.Random
import java.util.concurrent.CompletableFuture

/** A [range] that other nodes hold, with the bounds that this node has heard of last. */
internal class RemoteRange(
    override val range: KeyRange,
    private val changes: LeaderCalls,
    private val reads: RemoteReads,
    private val pending: PendingCalls,
    private val random: Random,
    private val leaderOf: () -> String?,
    /** Makes a change in the range with this ID, in case that this node leads it by now. */
    private val changeHere: (Long, LogOperation.Change) -> CompletableFuture<ChangeResult>,
) : RangeStore {

    override fun get(key: Bytes, consistency: Consistency, time: CallTime): CompletableFuture<Bytes?> =
        reads.read(range.id, RangeRead.Keys(listOf(key).readPrefix()), consistency, time) { (it as RangeReadResult.Values).values.first() }

    override fun getMany(keys: List<Bytes>, consistency: Consistency, time: CallTime): CompletableFuture<List<Bytes?>> =
        reads.read(range.id, RangeRead.Keys(keys.readPrefix()), consistency, time) { (it as RangeReadResult.Values).values }

    override fun scan(scan: Scan, consistency: Consistency, time: CallTime): CompletableFuture<ScanPage> {
        val short = Scan(scan.start.wireBound(), scan.end?.wireBound(), scan.limit)

        return reads.read(range.id, RangeRead.Page(short), consistency, time) { (it as RangeReadResult.Page).page }
    }

    override fun write(write: Write, time: CallTime): CompletableFuture<WriteResult> =
        pending.start(RemoteChange(LogOperation.ApplyWrite(write), time) { it })

    override fun split(key: Bytes, time: CallTime): CompletableFuture<Unit> =
        pending.start(RemoteChange(LogOperation.Split(key, newRangeId(random)), time) { })

    private inner class RemoteChange<T>(private val change: LogOperation.Change, time: CallTime, private val decode: (WriteResult) -> T) :
        LeaderCalls.LeaderCall<T, ChangeResult>(changes, time, range.id, leaderOf) {

        override fun performHere() = changeHere(range.id, change)

        override fun decode(answer: ReplicaMessage.Call) = (answer as? ReplicaMessage.ChangeAnswer)?.result

        override fun request(id: Long) = ReplicaMessage.ChangeRequest(id, change)

        override fun retryUnavailable(failure: StoreException.Unavailable) = tryAgain(failure)

        override fun accept(answer: ChangeResult) = when (answer) {
            is ChangeResult.Done -> finish(decode(answer.result))
            ChangeResult.KeysMoved -> fail(OutsideRangeException())
        }
    }
}

/** A getMany reply may be short. Bound the request as well, using the same prefix contract. */
private fun List<Bytes>.readPrefix(): List<Bytes> {
    var bytes = 0L
    val prefix = mutableListOf<Bytes>()
    for (key in this) {
        val bound = key.wireBound()
        bytes += bound.size + 8L
        if (prefix.size == MAX_REMOTE_READ_KEYS || bytes > Write.MAX_BYTES) break

        prefix += bound
    }

    return prefix
}

/** A prefix longer than any stored key has the same order against every stored key and split bound. */
private val MAX_WIRE_BOUND = Write.MAX_BYTES - entrySize(Bytes.EMPTY, null).toInt() + 1

private fun Bytes.wireBound(): Bytes = if (size > MAX_WIRE_BOUND) Bytes.owning(shared.copyOf(MAX_WIRE_BOUND)) else this
