package com.dashbrains.stoneforge.network

import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Returns an unused local address for each of [ids]. It avoids the ports that the operating system
 * gives to outgoing connections, because one of those could take the port of a node that is down.
 */
fun localAddresses(ids: List<String>): Map<String, InetSocketAddress> {
    val ports = generateSequence { (10_000..30_000).random() }.distinct().filter(::isFree).take(ids.size).toList()

    return ids.zip(ports) { id, port -> id to InetSocketAddress("127.0.0.1", port) }.toMap()
}

private fun isFree(port: Int): Boolean = try {
    ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", port)) }
    true
} catch (_: java.io.IOException) {
    false
}
