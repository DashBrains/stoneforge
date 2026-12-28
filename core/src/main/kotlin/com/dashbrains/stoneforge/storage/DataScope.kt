package com.dashbrains.stoneforge.storage

/** What another node wants if the range that it asks for has been cut on this node. */
internal enum class DataScope {
    /** The range and every range that was cut off it. */
    ALL,

    /** Nothing but the range as it is now. */
    ONLY_RANGE,

    /** The range and those that were cut off it, up to the first one that this node does not hold. */
    WHAT_IS_HELD,
}
