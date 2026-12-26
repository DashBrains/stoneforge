package com.dashbrains.stoneforge

/** Why a [KeyValueStore] call failed. The type says whether the call can be retried safely. */
sealed class StoreException(message: String, cause: Throwable?) : RuntimeException(message, cause) {

    /** The call had no effect. Retry it on [leaderId], or on another node when that is `null`. */
    class NotLeader(val leaderId: String?, cause: Throwable? = null) :
        StoreException("this node is not the leader, current leader: ${leaderId ?: "unknown"}", cause)

    /** The call had no effect because the node cannot serve it now. Retry it later. */
    class Unavailable(cause: Throwable? = null) : StoreException("the store cannot serve this call now", cause)

    /** The write may or may not take effect, so a blind retry can apply it twice. */
    class OutcomeUnknown(cause: Throwable? = null) : StoreException("the outcome of the write is unknown", cause)
}
