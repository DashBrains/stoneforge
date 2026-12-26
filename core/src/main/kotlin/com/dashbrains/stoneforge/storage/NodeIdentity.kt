package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.proto.NodeIdentityRecord
import com.google.protobuf.ByteString
import org.rocksdb.WriteBatch

/** Raise this when a change to the stored data would mislead older code or needs data that older code did not write. */
private const val FORMAT_VERSION = 3

/** No range uses this key, because the keys of ranges start with their ID and end in other names. */
private val IDENTITY_KEY = "node_identity".encodeToByteArray()

/**
 * Whose data a database holds. It never changes after the first start. The [splitKeys] are those of
 * the first ranges. [RangeList] holds the ranges that later splits have made of them.
 */
internal data class NodeIdentity(val nodeId: String, val members: Set<String>, val splitKeys: List<Bytes>) {
    init {
        KeyRange.requireValid(splitKeys)
    }

    /**
     * Stores this identity and the first ranges durably if [database] is new. Otherwise it fails unless the database
     * already belongs to the same identity. Call it before anything else uses the database.
     *
     * Another node ID or member list could give one term two leaders. With other split keys, two nodes
     * could hold different ranges under the same ID.
     */
    fun claim(database: NodeDatabase) {
        val stored = database.rocks.get(database.metadata, IDENTITY_KEY)?.let(NodeIdentityRecord::parseFrom)
        if (stored == null) {
            check(isUnused(database)) { "this data has an older format that this version cannot read, so start with an empty data directory" }
            return store(database)
        }

        check(stored.formatVersion == FORMAT_VERSION) { "this data has format ${stored.formatVersion}, but this version reads only format $FORMAT_VERSION" }
        check(stored.nodeId == nodeId) { "this data belongs to node ${stored.nodeId}, not $nodeId" }
        check(stored.membersList.toSet() == members) { "this data belongs to a cluster of ${stored.membersList}, not $members" }
        check(stored.splitKeysList.map { Bytes.of(it.toByteArray()) } == splitKeys) {
            "this data was created with other split keys, and they cannot change: it has ${stored.splitKeysCount} and the settings have ${splitKeys.size}"
        }
    }

    private fun store(database: NodeDatabase) {
        val record = NodeIdentityRecord.newBuilder()
            .setFormatVersion(FORMAT_VERSION)
            .setNodeId(nodeId)
            .addAllMembers(members)
            .addAllSplitKeys(splitKeys.map { ByteString.copyFrom(it.toByteArray()) })
            .build()

        WriteBatch().use { batch ->
            batch.put(database.metadata, IDENTITY_KEY, record.toByteArray())
            for (range in KeyRange.cutAt(splitKeys)) RangeList.put(batch, database, range)
            database.write(batch)
        }
        database.sync()
    }

    /** The first format had no identity record, but a node wrote other metadata before anything else. */
    private fun isUnused(database: NodeDatabase): Boolean = database.rocks.newIterator(database.metadata).use { iterator ->
        iterator.seekToFirst()
        iterator.status()

        !iterator.isValid
    }
}
