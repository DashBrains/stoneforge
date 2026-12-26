package com.dashbrains.stoneforge

/** Why a [KeyValueStore] call failed. The type says whether the call can be repeated. */
sealed class StoreException(message: String, cause: Throwable?) : RuntimeException(message, cause) {

    /** The call had no effect. The node found no leader in time, or it stopped. Retry it later or on another node. */
    class Unavailable(cause: Throwable? = null) : StoreException("the store cannot serve this call now", cause)

    /** The write or split may or may not take effect. Repeating a write blindly can apply it twice. Repeating a split is harmless. */
    class OutcomeUnknown(cause: Throwable? = null) : StoreException("the outcome of the call is unknown", cause)

    /**
     * The keys of the write, those of its conditions included, lie in more than one range. The write
     * had no effect, and repeating it is useless. A range starts at [splitKey], and the write has keys
     * on both sides of it. Two writes, one for each side, can work, but they are not atomic together.
     */
    class CrossesRanges(val splitKey: Bytes) : StoreException("the keys of the write lie in more than one range", null)
}
