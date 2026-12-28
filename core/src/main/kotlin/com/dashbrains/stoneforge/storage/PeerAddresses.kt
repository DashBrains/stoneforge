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

        put(record.nodeId, addressOf(record.host, record.port))
    }
}

/** Host and port alone. Two of them are equal whether or not one was looked up in the meantime. */
internal fun InetSocketAddress.unresolved(): InetSocketAddress = InetSocketAddress.createUnresolved(hostString, port)

/** Returns `null` for the empty [host] and zero [port] that stand for an unknown address. */
internal fun addressOf(host: String, port: Int): InetSocketAddress? {
    if (host.isEmpty() && port == 0) return null
    require(host.isNotBlank() && port in 1..65535) { "invalid peer address" }

    return InetSocketAddress.createUnresolved(host, port)
}
