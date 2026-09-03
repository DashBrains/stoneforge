package com.dashbrains.stoneforge.storage

/**
 * The canonical unsigned lexicographic byte-string comparator, per the "key model and
 * consistency" architecture document (`docs/architecture/01-key-model-and-consistency.md`):
 * compare the first differing byte as `0..255` (unsigned), lower sorts first; if one
 * key is a prefix of the other, the shorter key sorts first. This must match RocksDB's
 * built-in bytewise comparator exactly (proven in `ByteKeyOrderingTest` against a real
 * RocksDB instance) — installing a custom RocksDB comparator is prohibited by the
 * architecture because it would invalidate replicated ordering semantics, so this
 * comparator is used only for in-JVM ordering (e.g. sorting descriptors by start key),
 * never passed to RocksDB's `Options`.
 */
object UnsignedLexicographicByteArrayComparator : Comparator<ByteArray> {
    override fun compare(a: ByteArray, b: ByteArray): Int {
        val sharedLength = minOf(a.size, b.size)
        for (i in 0 until sharedLength) {
            val byteCompare = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (byteCompare != 0) return byteCompare
        }
        return a.size - b.size
    }
}

/**
 * An opaque, ordered byte string — the key-model's logical key/namespace representation.
 * Wraps a defensively-copied `ByteArray` so it has correct structural [equals]/[hashCode]
 * (unlike a raw `ByteArray`, which compares by reference) and orders by
 * [UnsignedLexicographicByteArrayComparator], the exact ordering every range/storage
 * type built on top of this needs.
 */
class ByteKey private constructor(private val bytes: ByteArray) : Comparable<ByteKey> {

    val size: Int get() = bytes.size

    /** Defensively copied — mutating the result cannot affect this [ByteKey]'s identity. */
    fun toByteArray(): ByteArray = bytes.copyOf()

    override fun compareTo(other: ByteKey): Int = UnsignedLexicographicByteArrayComparator.compare(bytes, other.bytes)

    override fun equals(other: Any?): Boolean = other is ByteKey && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = bytes.joinToString(prefix = "0x", separator = "") { "%02x".format(it) }

    companion object {
        val EMPTY = ByteKey(ByteArray(0))

        /** Copies [bytes] defensively; the source array remains safe to mutate afterward. */
        fun of(bytes: ByteArray): ByteKey = ByteKey(bytes.copyOf())
    }
}
