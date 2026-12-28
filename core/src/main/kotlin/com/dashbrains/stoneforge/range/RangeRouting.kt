package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.entrySize
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.ChangeResult
import com.dashbrains.stoneforge.raft.LeaderCalls
import com.dashbrains.stoneforge.raft.LogOperation
import com.dashbrains.stoneforge.raft.MAX_REMOTE_READ_KEYS
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.PendingCalls
import com.dashbrains.stoneforge.raft.RangeRead
import com.dashbrains.stoneforge.raft.RangeReadResult
import com.dashbrains.stoneforge.raft.RangeStore
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.TICK_MILLIS
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.OutsideRangeException
import io.microraft.executor.RaftNodeExecutor
import java.time.Clock
import java.util.Random
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** The host supplies the node's routing executor and the identity of each connected outgoing stream. */
internal class RangeRuntime(
    val executor: RaftNodeExecutor,
    val clock: Clock,
    val random: Random,
    /** Finds or opens outgoing streams even to peers with no range in common. */
    val streams: () -> Map<String, PeerStream> = { emptyMap() },
    val send: (target: String, rangeId: Long, message: ReplicaMessage) -> PeerStream? = { _, _, _ -> null },
)

/** The node-wide directory and the calls for ranges that have no local replica. */
internal class RangeRouting(
    nodeId: String,
    private val runtime: RangeRuntime,
    private val replicas: () -> List<Replica>,
) {
    val locations = RangeLocations()

    val pending = PendingCalls(runtime.executor)
    private val changes = LeaderCalls(nodeId, pending, runtime.random, runtime.send)
    private val reads = RemoteReads(nodeId, locations, pending, runtime.random, runtime.send)
    private val advertisements = RangeAdvertisements(nodeId, runtime.random.nextLong(), locations, runtime.streams) { target, message ->
        runtime.send(target, 0, message)
    }

    @Volatile
    private var closed = false

    fun start() {
        execute(::tick)
    }

    fun close() {
        closed = true
        execute(pending::close)
    }

    private fun tick() {
        if (closed) return

        advertisements.publish(replicas().mapNotNull(Replica::holding))
        runtime.executor.schedule(::tick, TICK_MILLIS, TimeUnit.MILLISECONDS)
    }

    fun remoteRange(range: KeyRange): RangeStore = RemoteRange(range)

    fun receive(sender: String, rangeId: Long, message: ReplicaMessage, handled: () -> Unit = {}) = execute {
        try {
            when (message) {
                is ReplicaMessage.Holdings -> advertisements.receive(sender, message)
                is ReplicaMessage.HoldingsAck -> advertisements.acknowledge(sender, message)
                is ReplicaMessage.Call -> if (!changes.receive(sender, rangeId, message)) reads.receive(sender, rangeId, message)
                else -> Unit
            }
        } finally {
            handled()
        }
    }

    fun connectionLost(stream: PeerStream) = execute {
        changes.connectionLost(stream)
        reads.connectionLost(stream)
    }

    fun execute(task: () -> Unit): Boolean = try {
        runtime.executor.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private inner class RemoteRange(override val range: KeyRange) : RangeStore {
        override fun get(key: Bytes, consistency: Consistency, time: CallTime) =
            getMany(listOf(key), consistency, time).thenApply { it.first() }

        override fun getMany(keys: List<Bytes>, consistency: Consistency, time: CallTime) =
            reads.read(range.id, RangeRead.Keys(keys.readPrefix()), consistency, time).thenApply { (it as RangeReadResult.Values).values }

        override fun scan(scan: Scan, consistency: Consistency, time: CallTime) =
            reads.read(range.id, RangeRead.Page(Scan(scan.start.wireBound(), scan.end?.wireBound(), scan.limit)), consistency, time).thenApply { (it as RangeReadResult.Page).page }

        override fun write(write: Write, time: CallTime) =
            pending.start(RemoteChange(range.id, LogOperation.ApplyWrite(write), time))

        override fun split(key: Bytes, time: CallTime) =
            pending.start(RemoteChange(range.id, LogOperation.Split(key, runtime.random.nextLong()), time)).thenApply { Unit }
    }

    private inner class RemoteChange(rangeId: Long, private val change: LogOperation.Change, time: CallTime) :
        LeaderCalls.LeaderCall<WriteResult, ChangeResult>(changes, time, rangeId, { locations[rangeId]?.leader }) {

        override fun decode(answer: ReplicaMessage.Call) = (answer as? ReplicaMessage.ChangeAnswer)?.result

        override fun request(id: Long) = ReplicaMessage.ChangeRequest(id, change)

        override fun retryUnavailable(failure: StoreException.Unavailable) = tryAgain(failure)

        override fun accept(answer: ChangeResult) = when (answer) {
            is ChangeResult.Done -> finish(answer.result)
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
