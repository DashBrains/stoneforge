package com.dashbrains.stoneforge.server

import java.net.InetSocketAddress

internal fun parseHostPort(label: String, value: String): InetSocketAddress {
    val port = value.substringAfterLast(':', missingDelimiterValue = "").toIntOrNull()
    val host = value.substringBeforeLast(':')
    require(port != null && port in 1..65_535 && host.isNotEmpty() && host.none { it.isWhitespace() || it == '/' }) {
        "$label needs host:port, got '$value'"
    }

    return InetSocketAddress.createUnresolved(host, port)
}
