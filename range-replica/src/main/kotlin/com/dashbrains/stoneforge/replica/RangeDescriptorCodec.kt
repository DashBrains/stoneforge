package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Binary serialization for [RangeDescriptor]. This is a self-contained internal
 * format, not the `client-v1.proto`/`admin-v1.proto` protobuf wire encoding — no
 * protobuf codegen is wired into the project yet (that is a separate, not-yet-scoped
 * concern); this task's acceptance criterion is a lossless round trip, which this
 * satisfies directly. `ULong.toLong()`/`Long.toULong()` reinterpret the same 64 bits,
 * so the signed/unsigned conversion below loses nothing.
 */
object RangeDescriptorCodec {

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
        DataInputStream(ByteArrayInputStream(bytes)).use { data ->
            val rangeId = data.readLong().toULong()
            val namespace = readByteKey(data)
            val startKey = readByteKey(data)
            val endKey = if (data.readBoolean()) readByteKey(data) else null
            val generation = data.readLong().toULong()
            val routingEpoch = data.readLong().toULong()
            val replicaCount = data.readInt()
            val replicas = (0 until replicaCount).map {
                ReplicaDescriptor(
                    nodeId = data.readLong().toULong(),
                    replicaId = data.readLong().toULong(),
                    serving = data.readBoolean(),
                    locallyFenced = data.readBoolean(),
                )
            }
            val leaderReplicaId = data.readLong().toULong()
            val restoreEpoch = data.readLong().toULong()
            val raftConfigurationId = readByteKey(data)
            val phase = DescriptorPhase.entries[data.readInt()]
            val transitionId = readByteKey(data)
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

    private fun readByteKey(data: DataInputStream): ByteKey {
        val length = data.readInt()
        val bytes = ByteArray(length)
        data.readFully(bytes)
        return ByteKey.of(bytes)
    }
}
