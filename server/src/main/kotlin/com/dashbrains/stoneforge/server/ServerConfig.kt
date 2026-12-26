package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.NodeOptions
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

private const val MEMBER_PREFIX = "member."

/** Server settings read from a Java properties file. The README lists its keys. */
internal data class ServerConfig(val node: NodeOptions, val clientAddress: InetSocketAddress) {

    companion object {
        fun load(path: Path): ServerConfig {
            require(Files.exists(path)) { "config file does not exist: $path" }

            val properties = Properties()
            Files.newInputStream(path).use { properties.load(it) }

            fun optional(key: String): String? = properties.getProperty(key)?.trim()?.ifBlank { null }
            fun required(key: String): String =
                requireNotNull(optional(key)) { "config key '$key' is missing or blank in $path" }

            val members = properties.stringPropertyNames()
                .filter { it.startsWith(MEMBER_PREFIX) }
                .associate { key -> key.removePrefix(MEMBER_PREFIX) to address(key, required(key)) }
            val defaults = NodeOptions(required("node.id"), members, Path.of(required("data.dir")))
            val snapshotEntryCount = optional("snapshot.entries")?.let { value ->
                requireNotNull(value.toIntOrNull()) { "config key 'snapshot.entries' needs a whole number, got '$value'" }
            }

            return ServerConfig(
                node = snapshotEntryCount?.let { defaults.copy(snapshotEntryCount = it) } ?: defaults,
                clientAddress = address("client.address", required("client.address")),
            )
        }

        private fun address(key: String, value: String): InetSocketAddress {
            val port = value.substringAfterLast(':', missingDelimiterValue = "").toIntOrNull()
            val host = value.substringBeforeLast(':')
            require(port != null && port in 1..65_535 && host.isNotBlank()) { "config key '$key' needs host:port, got '$value'" }

            return InetSocketAddress.createUnresolved(host, port)
        }
    }
}
