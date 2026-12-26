package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.NodeOptions
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import java.util.Properties

private const val MEMBER_PREFIX = "member."
private const val HEX_PREFIX = "0x"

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
            val defaults = NodeOptions(
                nodeId = required("node.id"),
                members = members,
                dataDirectory = Path.of(required("data.dir")),
                splitKeys = optional("split.keys")?.split(',')?.map { splitKey(it.trim()) }.orEmpty(),
            )
            val snapshotEntryCount = optional("snapshot.entries")?.let { value ->
                requireNotNull(value.toIntOrNull()) { "config key 'snapshot.entries' needs a whole number, got '$value'" }
            }

            return ServerConfig(
                node = snapshotEntryCount?.let { defaults.copy(snapshotEntryCount = it) } ?: defaults,
                clientAddress = address("client.address", required("client.address")),
            )
        }

        /** The file has no fixed encoding for other characters, and nodes that read them differently would disagree about the ranges. */
        private fun splitKey(text: String): Bytes {
            if (text.startsWith(HEX_PREFIX)) {
                return try {
                    Bytes.of(HexFormat.of().parseHex(text.removePrefix(HEX_PREFIX)))
                } catch (invalid: IllegalArgumentException) {
                    throw IllegalArgumentException("config key 'split.keys' has a key that starts with $HEX_PREFIX and is not hexadecimal", invalid)
                }
            }

            require(text.isNotEmpty()) { "config key 'split.keys' has an empty key" }
            require(text.all { it in ' '..'~' }) { "config key 'split.keys' can hold only ASCII text, so give other keys as hexadecimal after $HEX_PREFIX" }

            return Bytes.ofUtf8(text)
        }

        private fun address(key: String, value: String): InetSocketAddress {
            val port = value.substringAfterLast(':', missingDelimiterValue = "").toIntOrNull()
            val host = value.substringBeforeLast(':')
            require(port != null && port in 1..65_535 && host.isNotBlank()) { "config key '$key' needs host:port, got '$value'" }

            return InetSocketAddress.createUnresolved(host, port)
        }
    }
}
