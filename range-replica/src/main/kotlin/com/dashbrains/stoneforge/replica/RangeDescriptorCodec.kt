package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets

/**
 * Binary serialization for [RangeDescriptor]. This is a self-contained internal
 * format, not the `client-v1.proto`/`admin-v1.proto` protobuf wire encoding — no
 * protobuf codegen is wired into the project yet (that is a separate, not-yet-scoped
 * concern); this task's acceptance criterion is a lossless round trip, which this
 * satisfies directly. `ULong.toLong()`/`Long.toULong()` reinterpret the same 64 bits,
 * so the signed/unsigned conversion below loses nothing.
 *
 * [decode] treats [bytes] as untrusted (corrupted storage, a truncated read, or a
 * future peer on the wire): every length-prefixed field, the replica count, and the
 * phase ordinal are bounds-checked against what remains in the buffer *before* any
 * allocation, and leftover unconsumed bytes after a full decode are rejected as
 * malformed input, rather than silently ignored.
 */
object RangeDescriptorCodec {

    /** A defensive sanity ceiling — real replica sets are single/low-double digits. */
    private const val MAX_REPLICA_COUNT = 1024

    fun encode(descriptor: RangeDescriptor): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeLong(descriptor.rangeId.toLong())
            writeByteKey(data, descriptor.namespace)
            writeByteKey(data, descriptor.startKey)
            data.writeBoolean(descriptor.endKey != null)
            descriptor.endKey?.let { writeByteKey(data, it) }
            data.writeLong(descriptor.generation.toLong())
            data.writeLong(descriptor.routingEpoch.toLong())
            data.writeInt(descriptor.replicas.size)
            descriptor.replicas.forEach { replica ->
                data.writeLong(replica.nodeId.toLong())
                data.writeLong(replica.replicaId.toLong())
                writeString(data, replica.address)
                data.writeInt(replica.role.ordinal)
                data.writeBoolean(replica.serving)
                data.writeBoolean(replica.locallyFenced)
            }
            data.writeLong(descriptor.leaderReplicaId.toLong())
            data.writeLong(descriptor.restoreEpoch.toLong())
            writeByteKey(data, descriptor.raftConfigurationId)
            data.writeInt(descriptor.phase.ordinal)
            writeByteKey(data, descriptor.transitionId)
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): RangeDescriptor {
        val byteStream = ByteArrayInputStream(bytes)
        DataInputStream(byteStream).use { data ->
            val rangeId = data.readLong().toULong()
            val namespace = readByteKey(data, byteStream)
            val startKey = readByteKey(data, byteStream)
            val endKey = if (data.readBoolean()) readByteKey(data, byteStream) else null
            val generation = data.readLong().toULong()
            val routingEpoch = data.readLong().toULong()
            val replicaCount = data.readInt()
            require(replicaCount in 0..MAX_REPLICA_COUNT) {
                "invalid replica count: $replicaCount (must be 0..$MAX_REPLICA_COUNT)"
            }
            val replicas = (0 until replicaCount).map {
                ReplicaDescriptor(
                    nodeId = data.readLong().toULong(),
                    replicaId = data.readLong().toULong(),
                    address = readString(data, byteStream),
                    role = readEnum(data, ReplicaRole.entries, "role"),
                    serving = data.readBoolean(),
                    locallyFenced = data.readBoolean(),
                )
            }
            val leaderReplicaId = data.readLong().toULong()
            val restoreEpoch = data.readLong().toULong()
            val raftConfigurationId = readByteKey(data, byteStream)
            val phase = readEnum(data, DescriptorPhase.entries, "phase")
            val transitionId = readByteKey(data, byteStream)
            require(byteStream.available() == 0) {
                "malformed encoding: ${byteStream.available()} trailing byte(s) after a complete descriptor"
            }
            return RangeDescriptor(
                rangeId = rangeId,
                namespace = namespace,
                startKey = startKey,
                endKey = endKey,
                generation = generation,
                routingEpoch = routingEpoch,
                replicas = replicas,
                leaderReplicaId = leaderReplicaId,
                restoreEpoch = restoreEpoch,
                raftConfigurationId = raftConfigurationId,
                phase = phase,
                transitionId = transitionId,
            )
        }
    }

    private fun writeByteKey(data: DataOutputStream, key: ByteKey) {
        val bytes = key.toByteArray()
        data.writeInt(bytes.size)
        data.write(bytes)
    }

    private fun readByteKey(data: DataInputStream, byteStream: ByteArrayInputStream): ByteKey =
        ByteKey.of(readLengthPrefixedBytes(data, byteStream))

    private fun writeString(data: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        data.writeInt(bytes.size)
        data.write(bytes)
    }

    private fun readString(data: DataInputStream, byteStream: ByteArrayInputStream): String =
        String(readLengthPrefixedBytes(data, byteStream), StandardCharsets.UTF_8)

    private fun readLengthPrefixedBytes(data: DataInputStream, byteStream: ByteArrayInputStream): ByteArray {
        val length = data.readInt()
        require(length in 0..byteStream.available()) {
            "malformed encoding: declared field length $length, only ${byteStream.available()} byte(s) remain"
        }
        val bytes = ByteArray(length)
        data.readFully(bytes)
        return bytes
    }

    private fun <T : Enum<T>> readEnum(data: DataInputStream, values: List<T>, fieldName: String): T {
        val ordinal = data.readInt()
        require(ordinal in values.indices) { "malformed encoding: invalid $fieldName ordinal $ordinal" }
        return values[ordinal]
    }
}
