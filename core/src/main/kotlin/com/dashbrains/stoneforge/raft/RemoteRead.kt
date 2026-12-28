package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.storage.NodeList

/** How many keys a node asks another one for in one message. */
internal const val MAX_REMOTE_READ_KEYS = 1_024

internal sealed interface RangeRead {
    data class Keys(val keys: List<Bytes>) : RangeRead
    data class Page(val scan: Scan) : RangeRead

    /** The whole list of nodes, which only the internal range has. */
    data object Nodes : RangeRead
}

internal sealed interface RangeReadResult {
    data class Values(val values: List<Bytes?>) : RangeReadResult
    data class Page(val page: ScanPage) : RangeReadResult
    data class Nodes(val list: NodeList) : RangeReadResult
}
