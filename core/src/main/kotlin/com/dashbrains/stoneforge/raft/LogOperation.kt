package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.Write

/** An operation stored in the replicated log. */
internal sealed interface LogOperation {
    data class ApplyWrite(val write: Write) : LogOperation

    /** Committed by each new leader so that it knows how far the log is committed. */
    data object NewTerm : LogOperation
}

/** A read that runs against the applied state and never enters the log. */
internal sealed interface ReadOperation {
    data class Get(val key: Bytes) : ReadOperation

    data class GetMany(val keys: List<Bytes>) : ReadOperation

    data class ReadPage(val scan: Scan) : ReadOperation

    /** Only shows up to which entry the log is applied. */
    data object Nothing : ReadOperation
}
