package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.OutsideRangeException
import com.dashbrains.stoneforge.storage.RangeLeftException
import java.util.concurrent.CompletableFuture

/** How often a waiting call looks whether it can go on. */
internal const val TICK_MILLIS = 100L

/** Long enough for a new leader to take over. That took 3 to 6 seconds in 400 simulated elections. */
internal const val CALL_TICKS = 80
private const val BEST_EFFORT_TICKS = 10

/** How long a call may still take. A call that moves to another range takes the rest with it. */
internal class CallTime(var ticksLeft: Int = CALL_TICKS) {

    companion object {
        fun of(consistency: Consistency) = CallTime(if (consistency == Consistency.BEST_EFFORT) BEST_EFFORT_TICKS else CALL_TICKS)
    }
}

/**
 * The calls that one range answers. They are those of the whole store, except that a call fails with
 * [OutsideRangeException] if the range does not hold all of its keys, and with [RangeLeftException] if this node
 * gives up its replica. It had no effect then, and the caller must look up the new placement before trying again.
 */
internal interface RangeStore {
    /** The keys that the range holds at the moment. A split moves the end. */
    val range: KeyRange

    fun get(key: Bytes, consistency: Consistency = Consistency.STRONG, time: CallTime = CallTime.of(consistency)): CompletableFuture<Bytes?>

    fun getMany(keys: List<Bytes>, consistency: Consistency = Consistency.STRONG, time: CallTime = CallTime.of(consistency)): CompletableFuture<List<Bytes?>>

    fun scan(scan: Scan, consistency: Consistency = Consistency.STRONG, time: CallTime = CallTime.of(consistency)): CompletableFuture<ScanPage>

    fun write(write: Write, time: CallTime = CallTime()): CompletableFuture<WriteResult>

    fun split(key: Bytes, time: CallTime = CallTime()): CompletableFuture<Unit>
}
