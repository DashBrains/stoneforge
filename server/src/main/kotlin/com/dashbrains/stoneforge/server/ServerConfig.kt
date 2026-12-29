package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyGrouping
import com.dashbrains.stoneforge.NodeOptions
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.HexFormat
import java.util.Properties

private const val MEMBER_PREFIX = "member."
private const val HEX_PREFIX = "0x"
private const val MAX_RANGE_BYTES = "split.auto.max.bytes"
private const val PREFIX_BYTES = "split.auto.prefix.bytes"
private const val DELIMITER = "split.auto.delimiter"
private const val LOST_NODE_MINUTES = "lost.node.minutes"

/** Server settings read from a Java properties file. The README lists its keys. */
internal data class ServerConfig(
    val node: NodeOptions,
    val clientAddress: InetSocketAddress,
    val adminAddress: InetSocketAddress?,
) {

    companion object {
        fun load(path: Path): ServerConfig {
            require(Files.exists(path)) { "config file does not exist: $path" }

            val properties = Properties()
            Files.newInputStream(path).use { properties.load(it) }

            fun optional(key: String): String? = properties.getProperty(key)?.trim()?.ifBlank { null }
            fun required(key: String): String =
                requireNotNull(optional(key)) { "config key '$key' is missing or blank in $path" }

            val nodeId = required("node.id")
            val joinAddress = optional("join.address")?.let { address("join.address", it) }
            val splitKeys = optional("split.keys")
            val copies = wholeNumber("copies", optional("copies"))
            val members = properties.stringPropertyNames()
                .filter { it.startsWith(MEMBER_PREFIX) }
                .associate { key -> key.removePrefix(MEMBER_PREFIX) to address(key, required(key)) }
            if (joinAddress != null) {
                require(members.keys == setOf(nodeId)) { "config key 'join.address' requires exactly one member, 'member.$nodeId'" }
                require(splitKeys == null) { "config key 'split.keys' must be omitted with 'join.address' because the cluster supplies the keys" }
                require(copies == null) { "config key 'copies' must be omitted with 'join.address' because the cluster supplies the number" }
            }

            // Without its delimiter, an automatic split would separate keys that belong together.
            val delimiter = properties.getProperty(DELIMITER)?.also {
                require(it.isNotBlank() && it == it.trim()) { "config key '$DELIMITER' is blank or has a space at an end, so remove it or write the space as hexadecimal after $HEX_PREFIX" }
            }
            val defaults = NodeOptions(
                nodeId = nodeId,
                members = members,
                dataDirectory = Path.of(required("data.dir")),
                splitKeys = splitKeys?.split(',')?.map { keyBytes("split.keys", it.trim()) }.orEmpty(),
                autoSplit = autoSplit(properties.getProperty(MAX_RANGE_BYTES)?.trim(), properties.getProperty(PREFIX_BYTES)?.trim(), delimiter),
                joinThrough = joinAddress,
            )
            val snapshotEntryCount = wholeNumber("snapshot.entries", optional("snapshot.entries")) ?: defaults.snapshotEntryCount
            val lostNodeMinutes = wholeNumber(LOST_NODE_MINUTES, optional(LOST_NODE_MINUTES))
            require(lostNodeMinutes == null || lostNodeMinutes > 0) { "config key '$LOST_NODE_MINUTES' must be at least 1, got '$lostNodeMinutes'" }

            return ServerConfig(
                node = defaults.copy(
                    snapshotEntryCount = snapshotEntryCount,
                    copies = copies ?: defaults.copies,
                    replaceLostNodesAfter = lostNodeMinutes?.let { Duration.ofMinutes(it.toLong()) } ?: defaults.replaceLostNodesAfter,
                ),
                clientAddress = address("client.address", required("client.address")),
                adminAddress = optional("admin.address")?.let { address("admin.address", it) },
            )
        }

        private fun wholeNumber(key: String, value: String?): Int? = value?.let {
            requireNotNull(it.toIntOrNull()) { "config key '$key' needs a whole number, got '$it'" }
        }

        private fun autoSplit(maxBytes: String?, prefixBytes: String?, delimiter: String?): AutoSplit? {
            if (maxBytes == null) {
                require(prefixBytes == null && delimiter == null) { "config keys '$PREFIX_BYTES' and '$DELIMITER' require '$MAX_RANGE_BYTES'" }
                return null
            }

            val limit = requireNotNull(maxBytes.toLongOrNull()?.takeIf { it > 0 }) {
                "config key '$MAX_RANGE_BYTES' needs a positive whole number"
            }
            require(prefixBytes == null || delimiter == null) { "set only one of '$PREFIX_BYTES' and '$DELIMITER'" }
            val grouping = when {
                prefixBytes != null -> KeyGrouping.FixedPrefix(requireNotNull(prefixBytes.toIntOrNull()?.takeIf { it > 0 }) {
                    "config key '$PREFIX_BYTES' needs a positive whole number"
                })
                delimiter != null -> KeyGrouping.DelimitedPrefix(keyBytes(DELIMITER, delimiter))
                else -> KeyGrouping.EachKey
            }

            return AutoSplit(limit, grouping)
        }

        /** The file has no fixed encoding for other characters, and nodes that read them differently would disagree about the ranges. */
        private fun keyBytes(key: String, text: String): Bytes {
            if (text.startsWith(HEX_PREFIX)) {
                return try {
                    Bytes.of(HexFormat.of().parseHex(text.removePrefix(HEX_PREFIX)))
                } catch (invalid: IllegalArgumentException) {
                    throw IllegalArgumentException("config key '$key' has a value that starts with $HEX_PREFIX and is not hexadecimal", invalid)
                }
            }

            require(text.isNotEmpty()) { "config key '$key' has an empty value" }
            require(text.all { it in ' '..'~' }) { "config key '$key' can hold only ASCII text, so give other bytes as hexadecimal after $HEX_PREFIX" }

            return Bytes.ofUtf8(text)
        }

        private fun address(key: String, value: String): InetSocketAddress = parseHostPort("config key '$key'", value)
    }
}
