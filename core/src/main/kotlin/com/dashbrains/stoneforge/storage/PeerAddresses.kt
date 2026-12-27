package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.PeerAddressRecord
import java.net.InetSocketAddress

internal fun Map<String, InetSocketAddress?>.toPeerRecords(): List<PeerAddressRecord> = map { (id, address) ->
    val record = PeerAddressRecord.newBuilder().setNodeId(id)
    if (address != null) record.setHost(address.hostString).setPort(address.port)
    record.build()
}

internal fun List<PeerAddressRecord>.toPeerAddresses(): Map<String, InetSocketAddress?> = buildMap {
    for (record in this@toPeerAddresses) {
        require(record.nodeId.isNotBlank() && !containsKey(record.nodeId)) { "invalid or duplicate peer ID" }
        val address = if (record.host.isEmpty() && record.port == 0) {
            null
        } else {
            require(record.host.isNotBlank() && record.port in 1..65535) { "invalid peer address" }
            InetSocketAddress.createUnresolved(record.host, record.port)
        }

        put(record.nodeId, address)
    }
}
