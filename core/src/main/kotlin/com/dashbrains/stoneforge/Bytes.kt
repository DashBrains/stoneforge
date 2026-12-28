package com.dashbrains.stoneforge

/**
 * An immutable byte string used for keys and values.
 *
 * It orders by unsigned byte value, then by length, which is the order RocksDB's default
 * comparator uses. [toString] shows only the size so that keys and values stay out of logs.
 */
class Bytes private constructor(private val content: ByteArray) : Comparable<Bytes> {

    val size: Int get() = content.size

    fun toByteArray(): ByteArray = content.copyOf()

    /** The content itself and not a copy, for callers that only read it. Java code would see it without the annotation. */
    @get:JvmSynthetic
    internal val shared: ByteArray get() = content

    override fun compareTo(other: Bytes): Int = content.compareUnsigned(other.content)

    override fun equals(other: Any?): Boolean = other is Bytes && content.contentEquals(other.content)

    override fun hashCode(): Int = content.contentHashCode()

    override fun toString(): String = "Bytes(size=$size)"

    companion object {
        val EMPTY = Bytes(ByteArray(0))

        fun of(content: ByteArray): Bytes = Bytes(content.copyOf())

        /** Does not copy [content], so nobody may change it afterwards. */
        @JvmSynthetic
        internal fun owning(content: ByteArray): Bytes = Bytes(content)

        fun ofUtf8(text: String): Bytes = Bytes(text.encodeToByteArray())
    }
}

private fun ByteArray.compareUnsigned(other: ByteArray): Int = java.util.Arrays.compareUnsigned(this, other)
