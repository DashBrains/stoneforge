package com.dashbrains.stoneforge

/** Why a [KeyValueStore] call failed. The type says whether the call can be retried safely. */
sealed class StoreException(message: String, cause: Throwable?) : RuntimeException(message, cause) {

    /** The call had no effect. The node found no leader in time, or it stopped. Retry it later or on another node. */
    class Unavailable(cause: Throwable? = null) : StoreException("the store cannot serve this call now", cause)

    /** The write may or may not take effect, so a blind retry can apply it twice. */
    class OutcomeUnknown(cause: Throwable? = null) : StoreException("the outcome of the write is unknown", cause)
}
