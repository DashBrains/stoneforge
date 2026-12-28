package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.proto.NodeIdentityRecord
import com.google.protobuf.ByteString
import org.rocksdb.WriteBatch
import java.net.InetSocketAddress
import java.security.SecureRandom

/** Raise this when a change to the stored data would mislead older code or needs data that older code did not write. */
private const val FULL_PLACEMENT_FORMAT = 4
private const val PARTIAL_PLACEMENT_FORMAT = 5

/** No range uses this key, because the keys of ranges start with their ID and end in other names. */
private val IDENTITY_KEY = "node_identity".encodeToByteArray()

/**
 * Whose data a database holds. It never changes after the first start. [members] are the founders.
 * [copies] is the odd target for the first ranges. [RangeList] holds the ranges that later splits have made of the ranges defined by [splitKeys].
 */
internal data class NodeIdentity(
    val nodeId: String,
    val members: Set<String>,
    val splitKeys: List<Bytes>,
    val instanceId: Long = 0,
    val contacts: Map<String, InetSocketAddress?> = emptyMap(),
    val founderAddresses: Map<String, InetSocketAddress?> = emptyMap(),
    val copies: Int = members.size or 1,
) {
    val isFounder: Boolean get() = nodeId in members

    init {
        require(members.isNotEmpty()) { "a cluster needs at least one founder" }
        require(copies > 0 && copies % 2 == 1) { "copies must be positive and odd" }
        KeyRange.requireValid(splitKeys)
    }

    fun firstMembersOf(range: KeyRange): Set<String> =
        if (range.id in 1..splitKeys.size + 1L) firstRangeMembers(members, copies, (range.id - 1).toInt()) else members

    /**
     * Stores this identity and the first ranges durably if the database is new. Otherwise checks the
     * node, founders and split keys, then returns its existing identity. Call before opening any range.
     * A new database also gets the [peers], which are the instance IDs of the nodes that others have met.
     */
    fun claim(database: NodeDatabase, peers: Map<String, Long> = emptyMap()): NodeIdentity {
        val stored = read(database, nodeId) ?: return withInstanceId().also { it.store(database, peers) }

        check(stored.members == members) { "this data belongs to a cluster of ${stored.members}, not $members" }
        check(stored.copies == copies) { "this data was created with ${stored.copies} copies, which cannot change" }
        check(stored.splitKeys == splitKeys) {
            "this data was created with other split keys, and they cannot change: it has ${stored.splitKeys.size} and the settings have ${splitKeys.size}"
        }
        check(instanceId == 0L || stored.instanceId == instanceId) { "this data belongs to another instance of node $nodeId" }

        return stored
    }

    private fun withInstanceId(): NodeIdentity {
        if (instanceId != 0L) return this

        val random = SecureRandom()
        return copy(instanceId = generateSequence(random::nextLong).first { it != 0L })
    }

    private fun store(database: NodeDatabase, peers: Map<String, Long>) {
        val record = NodeIdentityRecord.newBuilder()
            .setFormatVersion(if (copies < members.size) PARTIAL_PLACEMENT_FORMAT else FULL_PLACEMENT_FORMAT)
            .setNodeId(nodeId)
            .addAllMembers(members)
            .addAllSplitKeys(splitKeys.map { ByteString.copyFrom(it.toByteArray()) })
            .setInstanceId(instanceId)
            .addAllContacts(contacts.toPeerRecords())
            .addAllFounderAddresses(founderAddresses.toPeerRecords())
            .setCopies(copies)
            .build()

        WriteBatch().use { batch ->
            batch.put(database.metadata, IDENTITY_KEY, record.toByteArray())
            for (range in KeyRange.cutAt(splitKeys)) {
                // A replacement in a cluster with full placement starts with an empty replica of each range.
                if (nodeId in firstMembersOf(range) || !isFounder && copies >= members.size) RangeList.put(batch, database, range)
            }
            for ((id, instanceId) in peers) KnownPeers.put(batch, database, id, instanceId)
            database.write(batch)
        }
        database.sync()
    }

    companion object {
        /** Returns null only for a fresh database. */
        fun read(database: NodeDatabase, nodeId: String): NodeIdentity? {
            val stored = database.rocks.get(database.metadata, IDENTITY_KEY)?.let(NodeIdentityRecord::parseFrom)
            if (stored == null) {
                check(isUnused(database)) { "this data has an older format that this version cannot read, so start with an empty data directory" }
                return null
            }

            val format = stored.formatVersion
            check(format == FULL_PLACEMENT_FORMAT || format == PARTIAL_PLACEMENT_FORMAT) {
                "this data has format $format, but this version reads formats $FULL_PLACEMENT_FORMAT and $PARTIAL_PLACEMENT_FORMAT"
            }
            val copies = if (stored.hasCopies()) stored.copies else stored.membersCount or 1
            check((copies < stored.membersCount) == (format == PARTIAL_PLACEMENT_FORMAT)) { "the data format disagrees with its range placement" }
            check(stored.nodeId == nodeId) { "this data belongs to node ${stored.nodeId}, not $nodeId" }
            check(stored.instanceId != 0L) { "this data has no instance ID for node $nodeId" }

            return NodeIdentity(
                nodeId, stored.membersList.toSet(), stored.splitKeysList.map { Bytes.of(it.toByteArray()) },
                instanceId = stored.instanceId, contacts = stored.contactsList.toPeerAddresses(),
                founderAddresses = stored.founderAddressesList.toPeerAddresses(),
                copies = copies,
            )
        }

        /** The first format had no identity record, but a node wrote other metadata before anything else. */
        private fun isUnused(database: NodeDatabase): Boolean = database.rocks.newIterator(database.metadata).use { iterator ->
            iterator.seekToFirst()
            iterator.status()

            !iterator.isValid
        }
    }
}

/** Rotates placement by one founder per first range. Every founder does this from the same sorted list. */
internal fun firstRangeMembers(founders: Set<String>, copies: Int, rangeIndex: Int): Set<String> {
    val ordered = founders.sorted()
    val start = rangeIndex % ordered.size

    return List(minOf(copies, ordered.size)) { ordered[(start + it) % ordered.size] }.toSet()
}
