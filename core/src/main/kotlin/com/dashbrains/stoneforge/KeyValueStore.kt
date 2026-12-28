package com.dashbrains.stoneforge

import java.util.concurrent.CompletableFuture

/**
 * An ordered, replicated key-value store.
 *
 * Every node of the cluster accepts every call. Reads are [Consistency.STRONG] unless the caller
 * asks for less. Failed calls complete with a [StoreException]. Cancelling a future does not stop
 * its call.
 *
 * The keys are divided into ranges. By default, one range holds all keys. [split] cuts a range in two
 * while the cluster runs. Calls that run meanwhile go on in the range that then holds their keys.
 *
 * On a node inside this process that holds the range, an [Consistency.EVENTUAL] read runs on the calling
 * thread and can block it for a disk read. Its future is complete when the call returns. All other futures
 * complete on a thread of the node. A callback that blocks holds up everything in one range, or all calls to
 * ranges on other nodes. If it waits for another call, it can wait until that call gives up. So hand off long or
 * blocking work.
 */
interface KeyValueStore {

    /** Returns the value of [key], or `null` if it does not exist. */
    fun get(key: Bytes, consistency: Consistency = Consistency.STRONG): CompletableFuture<Bytes?>

    /**
     * Returns the values of the first of these [keys], in the same order, with `null` for a key that
     * does not exist. An answer ends early if it gets large, has many keys or gets no value from one of
     * the ranges. It can hold fewer values than there are keys, but always at least one. Ask again for
     * the rest. The call fails if the range of the first key does not answer. The values can come from
     * different moments. [keys] must not be empty.
     */
    fun getMany(keys: List<Bytes>, consistency: Consistency = Consistency.STRONG): CompletableFuture<List<Bytes?>>

    /**
     * Reads up to [Scan.limit] entries in key order. One page is a consistent view of its range.
     * A page ends early at about 1 MiB and at the end of a range. It can be empty although more entries
     * follow, so only [ScanPage.nextKey] says whether to continue.
     */
    fun scan(scan: Scan, consistency: Consistency = Consistency.STRONG): CompletableFuture<ScanPage>

    /**
     * Applies every mutation in [write], or none of them if a condition does not hold.
     *
     * All its keys, those of the conditions included, must lie in one range. Otherwise the call fails
     * with [StoreException.CrossesRanges] and has no effect.
     *
     * Writes that run at the same time take effect in any order, even if one caller started them all.
     * An acknowledged write is on disk on a majority of the nodes that keep its range. If the call fails with
     * [StoreException.OutcomeUnknown], the write may or may not take effect.
     */
    fun write(write: Write): CompletableFuture<WriteResult>

    /**
     * Cuts the range that holds [key]. A new range with a leader of its own starts at [key], so from
     * then on no write can have keys on both sides of it. This cannot be undone.
     *
     * The call returns once the split is done on the leader of the range. If a range starts at [key]
     * already, it succeeds and changes nothing, so repeating it is harmless. If it fails with
     * [StoreException.OutcomeUnknown], the split may or may not take effect. For a moment after the
     * split, calls for keys from [key] on wait until the new range has a leader.
     *
     * [key] must not be empty and must fit into a write.
     */
    fun split(key: Bytes): CompletableFuture<Unit>

    fun put(key: Bytes, value: Bytes): CompletableFuture<WriteResult> = write(Write(listOf(Mutation.Put(key, value))))

    fun delete(key: Bytes): CompletableFuture<WriteResult> = write(Write(listOf(Mutation.Delete(key))))
}

/**
 * Mutations to apply in order, if every condition holds at the moment the write is applied. A
 * condition never sees outdated data, whatever [Consistency] the caller reads with.
 *
 * A write can hold up to [MAX_BYTES], because the nodes send each other every write in one message.
 */
data class Write(val mutations: List<Mutation>, val conditions: List<Condition> = emptyList()) {
    init {
        require(mutations.isNotEmpty()) { "a write needs at least one mutation" }
        require(sizeInBytes <= MAX_BYTES) { "a write can hold up to $MAX_BYTES bytes, got $sizeInBytes" }
    }

    /** Every key that the write changes or has a condition on. */
    internal val keys: List<Bytes> get() = mutations.map { it.key } + conditions.map { it.key }

    /** All keys and values, and a fixed amount for each mutation and condition. */
    internal val sizeInBytes: Long
        get() = mutations.sumOf { entrySize(it.key, (it as? Mutation.Put)?.value) } +
            conditions.sumOf { entrySize(it.key, it.expectedValue) }

    companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
    }
}

private const val ENTRY_OVERHEAD_BYTES = 32L

/** What a key and value take up in a message, rounded up. It keeps many tiny entries from passing as nothing. */
internal fun entrySize(key: Bytes, value: Bytes?): Long = ENTRY_OVERHEAD_BYTES + key.size + (value?.size ?: 0)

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
 * `null`. No entry may exist at [nextKey]. Later pages can see writes made after this one.
 */
data class ScanPage(val entries: List<Entry>, val nextKey: Bytes?)
