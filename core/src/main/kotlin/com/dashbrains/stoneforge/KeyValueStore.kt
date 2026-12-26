package com.dashbrains.stoneforge

import java.util.concurrent.CompletableFuture

/**
 * An ordered, replicated key-value store.
 *
 * Reads are linearizable: they see every write acknowledged before the read started. Failed
 * calls complete with a [StoreException]. Futures complete on the replica's own thread, so
 * hand off long or blocking work instead of running it in a callback.
 */
interface KeyValueStore {

    /** Returns the value of [key], or `null` if it does not exist. */
    fun get(key: Bytes): CompletableFuture<Bytes?>

    /** Reads up to [Scan.limit] entries in key order. One page is a consistent view of the store. */
    fun scan(scan: Scan): CompletableFuture<ScanPage>

    /**
     * Applies every mutation in [write], or none of them if a condition does not hold.
     *
     * An acknowledged write is on disk on a majority of nodes. If the call fails with
     * [StoreException.OutcomeUnknown], the write may or may not take effect.
     */
    fun write(write: Write): CompletableFuture<WriteResult>

    fun put(key: Bytes, value: Bytes): CompletableFuture<WriteResult> = write(Write(listOf(Mutation.Put(key, value))))

    fun delete(key: Bytes): CompletableFuture<WriteResult> = write(Write(listOf(Mutation.Delete(key))))
}

/** Mutations to apply in order, if every condition holds at the moment the write is applied. */
data class Write(val mutations: List<Mutation>, val conditions: List<Condition> = emptyList()) {
    init {
        require(mutations.isNotEmpty()) { "a write needs at least one mutation" }
    }
}

sealed interface Mutation {
    val key: Bytes

    data class Put(override val key: Bytes, val value: Bytes) : Mutation

    data class Delete(override val key: Bytes) : Mutation
}

/** Requires [key] to hold exactly [expectedValue], or not to exist when that is `null`. */
data class Condition(val key: Bytes, val expectedValue: Bytes?)

sealed interface WriteResult {
    data object Applied : WriteResult

    /** Nothing was written because the condition on [key] did not hold. */
    data class ConditionFailed(val key: Bytes) : WriteResult
}

/** The keys from [start], inclusive, to [end], exclusive. A `null` [end] reads to the last key. */
data class Scan(val start: Bytes, val end: Bytes?, val limit: Int) {
    init {
        require(limit > 0) { "scan limit must be positive, got $limit" }
    }
}

data class Entry(val key: Bytes, val value: Bytes)

/**
 * One page of a scan. Continue with a new [Scan] that starts at [nextKey], or stop when it is
 * `null`. Later pages can see writes made after this one.
 */
data class ScanPage(val entries: List<Entry>, val nextKey: Bytes?)
