package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * The keys from [start], inclusive, to [end], exclusive. A `null` [end] means up to the last key.
 * Each range has its own Raft group and its own copy of everything that Raft stores.
 */
internal data class KeyRange(val id: Int, val start: Bytes, val end: Bytes?) {

    operator fun contains(key: Bytes): Boolean = key >= start && (end == null || key < end)

    /** Where this range keeps [name] in the Raft log and the metadata. No range uses a key of another one. */
    fun storageKey(name: ByteArray): ByteArray = ByteBuffer.allocate(Int.SIZE_BYTES + name.size).putInt(id).put(name).array()

    companion object {
        /** The only range of a store that is not split. */
        val ALL = KeyRange(id = 1, start = Bytes.EMPTY, end = null)

        /** Returns the ranges in key order. A new one starts at each of [splitKeys]. */
        fun cutAt(splitKeys: List<Bytes>): List<KeyRange> {
            requireValid(splitKeys)
            val starts = listOf(Bytes.EMPTY) + splitKeys

            return starts.mapIndexed { index, start -> KeyRange(index + 1, start, starts.getOrNull(index + 1)) }
        }

        /** Each split key has to be above the one before it. Otherwise a range would hold no key at all. */
        fun requireValid(splitKeys: List<Bytes>) {
            var previous = Bytes.EMPTY

            for ((index, key) in splitKeys.withIndex()) {
                require(key > previous) { "split keys must not be empty and must be in ascending order, but number ${index + 1} is not above the one before it" }
                previous = key
            }
        }

        /** Tells lists of split keys apart, so that nodes can compare theirs in every message. */
        fun fingerprint(splitKeys: List<Bytes>): Long {
            val digest = MessageDigest.getInstance("SHA-256")

            for (key in splitKeys) {
                digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(key.size).array())
                digest.update(key.toByteArray())
            }

            return ByteBuffer.wrap(digest.digest()).getLong()
        }
    }
}
