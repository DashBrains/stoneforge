package com.dashbrains.stoneforge.standalone

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * Standalone-node configuration, loaded from an explicit file — never hardcoded and
 * never inferred from convention. Deliberately minimal (Java `Properties` format, two
 * required keys) for this skeleton stage; a richer format is expected once there is
 * more than node identity and a data directory to configure.
 */
data class NodeConfig(
    val nodeId: String,
    val dataDir: Path,
) {
    companion object {
        fun load(path: Path): NodeConfig {
            require(Files.exists(path)) { "config file does not exist: $path" }
            val properties = Properties()
            Files.newInputStream(path).use { properties.load(it) }

            val nodeId = properties.getProperty("node.id")
                ?.trim()
                ?.ifBlank { null }
                ?: error("missing required config key 'node.id' in $path (must be non-blank)")
            val dataDirRaw = properties.getProperty("data.dir")
                ?.trim()
                ?.ifBlank { null }
                ?: error("missing required config key 'data.dir' in $path (must be non-blank)")

            return NodeConfig(nodeId = nodeId, dataDir = Path.of(dataDirRaw))
        }
    }
}
