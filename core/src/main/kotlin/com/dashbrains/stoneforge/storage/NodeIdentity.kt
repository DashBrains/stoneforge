package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.proto.NodeIdentityRecord
import com.google.protobuf.ByteString
import org.rocksdb.WriteBatch
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom

/** Raise this when a change to the stored data would mislead older code or needs data that older code did not write. */
private const val FORMAT_VERSION = 7

/** No range uses this key, because the keys of ranges start with their ID and end in other names. */
private val IDENTITY_KEY = "node_identity".encodeToByteArray()

/** How many nodes keep each range, unless the settings say otherwise. */
internal const val DEFAULT_COPIES = 3

/**
 * Whose data a database holds. It never changes after the first start. [members] are the founders.
 * [splitKeys], [copies] and the founders decide which ranges a new cluster has and who keeps them.
 * [RangeList] holds the ranges that this node has today.
 */
internal data class NodeIdentity(
    val nodeId: String,
    val members: Set<String>,
    val splitKeys: List<Bytes>,
    val instanceId: Long = 0,
    val founderAddresses: Map<String, InetSocketAddress?> = emptyMap(),
    val copies: Int = DEFAULT_COPIES,
) {
    val isFounder: Boolean get() = nodeId in members

    /** How many voters a complete range has. A cluster can have fewer founders than [copies]. */
    val votersPerRange: Int get() = minOf(copies, members.size)

    init {
        require(members.isNotEmpty()) { "a cluster needs at least one founder" }
        requireValidCopies(copies)
        KeyRange.requireValid(splitKeys)
    }

    /**
     * Returns the founders that keep [range] in a new cluster. The cluster range has the same ones as the first range. For a
     * range that a split created, the database says who kept it first, so this returns nobody.
     */
    fun firstMembersOf(range: KeyRange): Set<String> = when (range.id) {
        KeyRange.CLUSTER.id -> firstRangeMembers(members, copies, 0)
        in 1..splitKeys.size + 1L -> firstRangeMembers(members, copies, (range.id - 1).toInt())
        else -> emptySet()
    }

    /**
     * The same on all nodes that agree on the first ranges and on who keeps them. The nodes compare it in
     * every message, because others would look for some keys in the wrong place.
     */
    fun placementHash(): Long {
        val digest = MessageDigest.getInstance("SHA-256")
        val parts = listOf(copies.toString().encodeToByteArray(), members.size.toString().encodeToByteArray()) +
            members.sorted().map(String::encodeToByteArray) + splitKeys.map(Bytes::toByteArray)

        for (part in parts) {
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(part.size).array())
            digest.update(part)
        }

        return ByteBuffer.wrap(digest.digest()).getLong()
    }

    /**
     * Stores this identity and the first ranges durably if the database is new. Otherwise checks the
     * node, founders and split keys, then returns its existing identity. Call before opening any range.
     * A new database also gets [nodes], which is the list that the cluster gave a node that joined,
     * and [metFounders], which are the instances of the founders that this list lacks.
     */
    fun claim(database: NodeDatabase, nodes: NodeList? = null, metFounders: Map<String, Long> = emptyMap()): NodeIdentity {
        val stored = read(database, nodeId) ?: return withInstanceId().also { it.store(database, nodes, metFounders) }

        check(stored.members == members) { "this data belongs to a cluster of ${stored.members}, not $members" }
        check(stored.copies == copies) { "this data was created with ${stored.copies} copies, which cannot change" }
        check(stored.splitKeys == splitKeys) {
            "this data was created with other split keys, and they cannot change: it has ${stored.splitKeys.size} and the settings have ${splitKeys.size}"
        }
        check(instanceId == 0L || stored.instanceId == instanceId) { "this data belongs to another instance of node $nodeId" }

        return stored
    }

    private fun withInstanceId(): NodeIdentity = if (instanceId != 0L) this else copy(instanceId = newInstanceId())

    private fun store(database: NodeDatabase, nodes: NodeList?, metFounders: Map<String, Long>) {
        val record = recordOf(nodeId, instanceId)
            .addAllMembers(members)
            .addAllSplitKeys(splitKeys.map { ByteString.copyFrom(it.toByteArray()) })
            .addAllFounderAddresses(founderAddresses.toPeerRecords())
            .setCopies(copies)
            .build()

        WriteBatch().use { batch ->
            batch.put(database.metadata, IDENTITY_KEY, record.toByteArray())
            // A node that joined holds no range until it becomes a member of one.
            for (range in KeyRange.cutAt(splitKeys) + KeyRange.CLUSTER) {
                if (nodeId in firstMembersOf(range)) RangeList.put(batch, database, LocalRange(range))
            }
            nodes?.let { StoredNodeList.put(batch, database, it) }
            for ((id, instanceId) in metFounders) KnownPeers.put(batch, database, id, instanceId)
            database.write(batch)
        }
        database.sync()
    }

    companion object {
        /** Returns `null` for a fresh database and for one whose node has not finished to join a cluster. */
        fun read(database: NodeDatabase, nodeId: String): NodeIdentity? {
            val stored = readRecord(database, nodeId)?.takeIf { it.membersCount > 0 } ?: return null

            return NodeIdentity(
                nodeId, stored.membersList.toSet(), stored.splitKeysList.map { Bytes.of(it.toByteArray()) },
                instanceId = stored.instanceId, founderAddresses = stored.founderAddressesList.toPeerAddresses(),
                copies = stored.copies,
            )
        }

        /**
         * Returns the instance ID with which the node asks to join a cluster. It is on the disk before the cluster
         * hears of it. A node that crashed while it joined therefore asks again as the same instance.
         */
        fun prepareToJoin(database: NodeDatabase, nodeId: String): Long {
            readRecord(database, nodeId)?.let { return it.instanceId }
            val instanceId = newInstanceId()

            WriteBatch().use { batch ->
                batch.put(database.metadata, IDENTITY_KEY, recordOf(nodeId, instanceId).build().toByteArray())
                database.write(batch)
            }
            database.sync()

            return instanceId
        }

        /** Whether [prepareToJoin] ran on this database, but the node has not joined since. */
        fun isJoining(database: NodeDatabase, nodeId: String): Boolean = readRecord(database, nodeId)?.membersCount == 0

        private fun newInstanceId(): Long = generateSequence(SecureRandom()::nextLong).first { it != 0L }

        private fun recordOf(nodeId: String, instanceId: Long): NodeIdentityRecord.Builder =
            NodeIdentityRecord.newBuilder().setFormatVersion(FORMAT_VERSION).setNodeId(nodeId).setInstanceId(instanceId)

        private fun readRecord(database: NodeDatabase, nodeId: String): NodeIdentityRecord? {
            val stored = database.rocks.get(database.metadata, IDENTITY_KEY)?.let(NodeIdentityRecord::parseFrom)
            if (stored == null) {
                check(isUnused(database)) { "this data has an older format that this version cannot read, so start with an empty data directory" }
                return null
            }

            check(stored.formatVersion == FORMAT_VERSION) {
                "this data has format ${stored.formatVersion}, but this version reads only format $FORMAT_VERSION"
            }
            check(stored.nodeId == nodeId) { "this data belongs to node ${stored.nodeId}, not $nodeId" }
            check(stored.instanceId != 0L) { "this data has no instance ID for node $nodeId" }

            return stored
        }

        /** The first format had no identity record, but a node wrote other metadata before anything else. */
        private fun isUnused(database: NodeDatabase): Boolean = database.rocks.newIterator(database.metadata).use { iterator ->
            iterator.seekToFirst()
            iterator.status()

            !iterator.isValid
        }
    }
}

/** With an even number, one more copy would cost no more failures and one fewer would allow as many. */
internal fun requireValidCopies(copies: Int) = require(copies > 0 && copies % 2 == 1) { "the number of copies must be positive and odd, got $copies" }

/** Rotates placement by one founder per first range. Every founder does this from the same sorted list. */
internal fun firstRangeMembers(founders: Set<String>, copies: Int, rangeIndex: Int): Set<String> {
    val ordered = founders.sorted()
    val start = rangeIndex % ordered.size

    return List(minOf(copies, ordered.size)) { ordered[(start + it) % ordered.size] }.toSet()
}
