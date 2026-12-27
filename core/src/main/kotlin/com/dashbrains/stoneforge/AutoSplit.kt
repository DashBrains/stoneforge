package com.dashbrains.stoneforge

import java.nio.charset.StandardCharsets.ISO_8859_1

/**
 * Splits each range that grows larger than [maxRangeBytes]. The node that leads a range decides, and any
 * node can come to lead it, so give all nodes the same settings.
 *
 * A node checks a range only once it takes more than that in memory and in files. RocksDB compresses
 * the files, so a range with repetitive data can first hold several times as many bytes.
 *
 * An automatic split never separates the keys of one group. All keys of a write must lie in one range,
 * so choose a [keyGrouping] that puts keys which you write together into one group.
 */
data class AutoSplit(val maxRangeBytes: Long, val keyGrouping: KeyGrouping = KeyGrouping.EachKey) {
    init {
        require(maxRangeBytes > 0) { "the largest size of a range must be positive, got $maxRangeBytes" }
    }
}

/** Says which keys an automatic split keeps together. The first split keys and [KeyValueStore.split] can still separate them. */
sealed class KeyGrouping {

    /** The first key that a group can hold. All keys between it and any key of the group belong to the group. */
    internal abstract fun startOf(key: Bytes): Bytes

    /** Each key is a group of its own. */
    data object EachKey : KeyGrouping() {
        override fun startOf(key: Bytes): Bytes = key
    }

    /** Keys with the same first [length] bytes form a group. A shorter key is a group of its own. */
    data class FixedPrefix(val length: Int) : KeyGrouping() {
        init {
            require(length > 0) { "the key prefix length must be positive" }
        }

        override fun startOf(key: Bytes): Bytes =
            if (key.size <= length) key else Bytes.of(key.toByteArray().copyOf(length))
    }

    /** Keys that are the same up to and including the first [delimiter] form a group. A key without it is a group of its own. */
    data class DelimitedPrefix(val delimiter: Bytes) : KeyGrouping() {
        init {
            require(delimiter.size > 0) { "the key delimiter must not be empty" }
        }

        /** Latin-1 turns each byte into one character, so an index in the text is also one in the bytes. */
        private val pattern = String(delimiter.toByteArray(), ISO_8859_1)

        override fun startOf(key: Bytes): Bytes {
            val bytes = key.toByteArray()
            val index = String(bytes, ISO_8859_1).indexOf(pattern)

            return if (index < 0) key else Bytes.of(bytes.copyOf(index + delimiter.size))
        }
    }
}
