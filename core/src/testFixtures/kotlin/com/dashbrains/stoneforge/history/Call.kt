package com.dashbrains.stoneforge.history

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import java.util.concurrent.CompletableFuture

/** One client call. [end] is `null` when the client never learned the outcome. */
class Call(val request: Request, val start: Long) {
    var end: Long? = null
    var response: Any? = null

    /** Whether the store reported that it does not know the outcome. Otherwise, a call without an [end] may still run. */
    var isOutcomeUnknown = false

    override fun toString() = "[$start..${end ?: "?"}] $request -> ${if (end == null) "?" else response}"
}

sealed interface Request {
    data class Get(val key: Bytes) : Request
    data class ReadPage(val scan: Scan) : Request
    data class Apply(val write: Write) : Request

    /** Its answer is [WriteResult.Applied]. */
    data class Split(val key: Bytes) : Request
}

/** The answer to a write with keys in more than one range, one of which starts at [splitKey]. It had no effect. */
data class CrossedRanges(val splitKey: Bytes)

/** Only reads use [consistency]. */
fun KeyValueStore.execute(request: Request, consistency: Consistency = Consistency.STRONG): CompletableFuture<out Any?> = when (request) {
    is Request.Get -> get(request.key, consistency)
    is Request.ReadPage -> scan(request.scan, consistency)
    is Request.Apply -> {
        val answer = CompletableFuture<Any?>()
        write(request.write).whenComplete { result, failure ->
            when (failure) {
                null -> answer.complete(result)
                is StoreException.CrossesRanges -> answer.complete(CrossedRanges(failure.splitKey))
                else -> answer.completeExceptionally(failure)
            }
        }
        answer
    }
    is Request.Split -> {
        val answer = CompletableFuture<Any?>()
        split(request.key).whenComplete { _, failure -> if (failure == null) answer.complete(WriteResult.Applied) else answer.completeExceptionally(failure) }
        answer
    }
}
