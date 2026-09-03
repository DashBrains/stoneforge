package com.dashbrains.stoneforge.storage

import java.nio.ByteBuffer

/** The internal key an [InternalKeyCodec.encode] call produces, decoded back into its parts. */
data class DecodedInternalKey(val namespace: ByteKey, val key: ByteKey)

/**
 * Namespace-prefixed internal key codec, per the key-model document: "namespaces
 * isolate keyspaces and are encoded by an internal collision-proof codec rather than
 * by reserving a user-visible key prefix." Encodes `(namespace, key)` as a fixed-width
 * big-endian namespace-length prefix, followed by the namespace bytes, followed by the
 * key bytes.
 *
 * This is collision-proof: two distinct `(namespace, key)` pairs can never encode to
 * the same bytes. If two encodings were equal, their leading 4-byte length prefixes
 * would be equal (so the namespaces have equal declared length `L`), which forces the
 * next `L` bytes — the full namespace, given the declared length is accurate by
 * construction — to be equal too, and therefore so is the remaining suffix (the key).
 * A naive `namespace + key` concatenation is not collision-proof: namespace `"ab"` with
 * key `"c"` and namespace `"a"` with key `"bc"` would both concatenate to `"abc"`.
 *
 * It also preserves ordering within a namespace: two keys under the identical
 * namespace share the identical length-prefix-plus-namespace bytes, so
 * [UnsignedLexicographicByteArrayComparator] on the encoded form orders exactly as it
 * would on the raw keys (a shared prefix never affects suffix ordering). Different
 * namespaces sort by declared length first, then namespace content, then key — forming
 * disjoint, non-interleaved ranges in the encoded keyspace, which is what "preserve
 * namespace isolation" requires: a scan bounded to one namespace's encoded range never
 * crosses into another namespace's.
 */
object InternalKeyCodec {
    private const val LENGTH_PREFIX_BYTES = 4

    fun encode(namespace: ByteKey, key: ByteKey): ByteKey {
        val namespaceBytes = namespace.toByteArray()
        val keyBytes = key.toByteArray()
        val buffer = ByteBuffer.allocate(LENGTH_PREFIX_BYTES + namespaceBytes.size + keyBytes.size)
        buffer.putInt(namespaceBytes.size)
        buffer.put(namespaceBytes)
        buffer.put(keyBytes)
        return ByteKey.of(buffer.array())
    }

    fun decode(internalKey: ByteKey): DecodedInternalKey {
        val bytes = internalKey.toByteArray()
        require(bytes.size >= LENGTH_PREFIX_BYTES) { "internal key too short to contain a namespace-length prefix: ${bytes.size} bytes" }
        val buffer = ByteBuffer.wrap(bytes)
        val namespaceLength = buffer.int
        require(namespaceLength in 0..(bytes.size - LENGTH_PREFIX_BYTES)) {
            "declared namespace length $namespaceLength does not fit in ${bytes.size - LENGTH_PREFIX_BYTES} remaining bytes"
        }
        val namespaceBytes = ByteArray(namespaceLength)
        buffer.get(namespaceBytes)
        val keyBytes = ByteArray(buffer.remaining())
        buffer.get(keyBytes)
        return DecodedInternalKey(ByteKey.of(namespaceBytes), ByteKey.of(keyBytes))
    }
}
