package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.entrySize
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * The keys from [start], inclusive, to [end], exclusive. A `null` [end] means up to the last key.
 * Each range has its own Raft group and its own copy of everything that Raft stores.
 *
 * A split moves the end of a range to an earlier key. Its ID and its start never change.
 */
internal data class KeyRange(val id: Long, val start: Bytes, val end: Bytes?) {

    /** The ID for logs and file names. */
    val label: String get() = labelOf(id)

    /** Whether this is the internal range that holds the list of the nodes. Its keys are not those of the store. */
    val isCluster: Boolean get() = id == CLUSTER.id

    operator fun contains(key: Bytes): Boolean = key >= start && isBefore(key, end)

    /** Where this range keeps [name] in the Raft log and the metadata. No range uses a key of another one. */
    fun storageKey(name: ByteArray): ByteArray = ByteBuffer.allocate(Long.SIZE_BYTES + name.size).putLong(id).put(name).array()

    companion object {
        /** The only range of a store that is not split. */
        val ALL = KeyRange(id = 1, start = Bytes.EMPTY, end = null)

        /** Holds the records of the nodes, in a column family of its own. It is never split. */
        val CLUSTER = KeyRange(id = 0, start = Bytes.EMPTY, end = null)

        fun labelOf(id: Long): String = java.lang.Long.toUnsignedString(id)

        /** Whether [key] lies before [end]. A `null` [end] comes after every key. */
        fun isBefore(key: Bytes, end: Bytes?): Boolean = end == null || key < end

        /** Returns the first ranges of a cluster in key order. A new one starts at each of [splitKeys]. */
        fun cutAt(splitKeys: List<Bytes>): List<KeyRange> {
            requireValid(splitKeys)
            val starts = listOf(Bytes.EMPTY) + splitKeys

            return starts.mapIndexed { index, start -> KeyRange(index + 1L, start, end = splitKeys.getOrNull(index)) }
        }

        /** Each split key has to be above the one before it. Otherwise a range would hold no key at all. */
        fun requireValid(splitKeys: List<Bytes>) {
            var previous = Bytes.EMPTY

            for ((index, key) in splitKeys.withIndex()) {
                requireShort(key)
                require(key > previous) { "split keys must not be empty and must be in ascending order, but number ${index + 1} is not above the one before it" }
                previous = key
            }
        }

        /** The nodes send each other the ends of a range, so a split key has the same limit as a write. */
        fun requireShort(splitKey: Bytes) =
            require(entrySize(splitKey, null) <= Write.MAX_BYTES) { "a split key can hold up to ${Write.MAX_BYTES} bytes, got ${splitKey.size}" }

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

/** The range does not hold a key of the call, for example because of a split. The call had no effect here. */
internal class OutsideRangeException : RuntimeException("a key lies outside the range", null, false, false)
