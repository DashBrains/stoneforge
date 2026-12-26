package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Write

/** An operation stored in the replicated log. */
internal sealed interface LogOperation {
    data class ApplyWrite(val write: Write) : LogOperation

    /** Committed by each new leader so that it knows how far the log is committed. */
    data object NewTerm : LogOperation
}

/** Shows only up to which entry the log is applied. MicroRaft adds that to every answer. It never enters the log. */
internal data object AppliedIndexQuery
