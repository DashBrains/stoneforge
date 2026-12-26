package com.dashbrains.stoneforge.server

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/** Server settings read from a Java properties file with the keys `node.id` and `data.dir`. */
data class NodeConfig(val nodeId: String, val dataDir: Path) {

    companion object {
        fun load(path: Path): NodeConfig {
            require(Files.exists(path)) { "config file does not exist: $path" }

            val properties = Properties()
            Files.newInputStream(path).use { properties.load(it) }

            fun required(key: String): String = properties.getProperty(key)?.trim()?.ifBlank { null }
                ?: throw IllegalArgumentException("config key '$key' is missing or blank in $path")

            return NodeConfig(nodeId = required("node.id"), dataDir = Path.of(required("data.dir")))
        }
    }
}
