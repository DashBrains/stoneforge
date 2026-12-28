package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage

internal const val MAX_REMOTE_READ_KEYS = 1_024

internal sealed interface RangeRead {
    data class Keys(val keys: List<Bytes>) : RangeRead
    data class Page(val scan: Scan) : RangeRead
}

internal sealed interface RangeReadResult {
    data class Values(val values: List<Bytes?>) : RangeReadResult
    data class Page(val page: ScanPage) : RangeReadResult
}
