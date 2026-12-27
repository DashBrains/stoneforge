package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyGrouping
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ServerConfigTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `automatic splitting is off without settings`() {
        assertNull(load("").node.autoSplit)
    }

    @Test
    fun `reads the size and group settings`() {
        val size = "split.auto.max.bytes=4294967296"
        assertEquals(AutoSplit(4_294_967_296), load(size).node.autoSplit)
        assertEquals(AutoSplit(4_294_967_296, KeyGrouping.FixedPrefix(2)), load("$size \nsplit.auto.prefix.bytes=2 ").node.autoSplit)
        assertEquals(
            AutoSplit(4_294_967_296, KeyGrouping.DelimitedPrefix(Bytes.of(byteArrayOf(0, -1)))),
            load("$size\nsplit.auto.delimiter=0x00ff").node.autoSplit,
        )
        assertEquals(
            AutoSplit(4_294_967_296, KeyGrouping.DelimitedPrefix(Bytes.ofUtf8("::"))),
            load("$size\nsplit.auto.delimiter=::").node.autoSplit,
        )
    }

    @Test
    fun `rejects invalid or conflicting automatic split settings`() {
        for (settings in listOf(
            "split.auto.max.bytes=0",
            "split.auto.max.bytes=-1",
            "split.auto.max.bytes=1.5",
            "split.auto.max.bytes=9223372036854775808",
            "split.auto.prefix.bytes=1",
            "split.auto.delimiter=a",
            "split.auto.max.bytes=1\nsplit.auto.prefix.bytes=0",
            "split.auto.max.bytes=1\nsplit.auto.prefix.bytes=a",
            "split.auto.max.bytes=",
            "split.auto.max.bytes=1\nsplit.auto.prefix.bytes=",
            "split.auto.max.bytes=1\nsplit.auto.delimiter=",
            "split.auto.max.bytes=1\nsplit.auto.delimiter=\\ ",
            "split.auto.max.bytes=1\nsplit.auto.delimiter=a ",
            "split.auto.max.bytes=1\nsplit.auto.delimiter=0x",
            "split.auto.max.bytes=1\nsplit.auto.delimiter=0xgg",
            "split.auto.max.bytes=1\nsplit.auto.delimiter=\\u00e9",
            "split.auto.max.bytes=1\nsplit.auto.prefix.bytes=1\nsplit.auto.delimiter=-",
        )) {
            assertFailsWith<IllegalArgumentException>(settings) { load(settings) }
        }
    }

    private fun load(settings: String): ServerConfig {
        val file = directory.resolve("node.properties")
        file.writeText("node.id=n1\ndata.dir=data\nmember.n1=localhost:9000\nclient.address=localhost:8000\n$settings")

        return ServerConfig.load(file)
    }
}
