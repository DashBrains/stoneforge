package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyGrouping
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ServerConfigTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `join and admin are off by default`() {
        val config = load("")

        assertNull(config.node.joinThrough)
        assertNull(config.adminAddress)
    }

    @Test
    fun `reads the peer address to join and the separate admin address`() {
        val config = load("join.address=seed:9100\nadmin.address=localhost:9200\n")

        assertEquals(InetSocketAddress.createUnresolved("seed", 9100), config.node.joinThrough)
        assertEquals(InetSocketAddress.createUnresolved("localhost", 9200), config.adminAddress)
        assertEquals(setOf("n1"), config.node.members.keys)
    }

    @Test
    fun `names a malformed join or admin address`() {
        for (key in listOf("join.address", "admin.address")) {
            val failure = assertFailsWith<IllegalArgumentException> { load("$key=localhost:0") }
            assertContains(checkNotNull(failure.message), "config key '$key' needs host:port")
        }
    }

    @Test
    fun `a joining server must declare just its own member and take its split keys and copies from the cluster`() {
        val settings = listOf(
            "member.n2=localhost:9001" to "'member.n1'",
            "node.id=n2" to "'member.n2'",
            "split.keys=k" to "'split.keys'",
            "copies=3" to "'copies'",
        )
        for ((line, key) in settings) {
            val failure = assertFailsWith<IllegalArgumentException> { load("join.address=seed:9100\n$line") }
            assertContains(checkNotNull(failure.message), key)
        }
    }

    @Test
    fun `keeps three copies unless the settings say otherwise`() {
        assertEquals(3, load("").node.copies)
        assertEquals(5, load("copies=5").node.copies)
        for (invalid in listOf("0", "2", "-3", "three", "3.0")) assertFailsWith<IllegalArgumentException>(invalid) { load("copies=$invalid") }
    }

    @Test
    fun `a server counts as lost after 30 minutes unless the settings say otherwise`() {
        assertEquals(Duration.ofMinutes(30), load("").node.replaceLostNodesAfter)
        assertEquals(Duration.ofMinutes(5), load("lost.node.minutes= 5").node.replaceLostNodesAfter)
        for (invalid in listOf("0", "-1", "1.5", "5m")) {
            val failure = assertFailsWith<IllegalArgumentException>(invalid) { load("lost.node.minutes=$invalid") }
            assertContains(checkNotNull(failure.message), "config key 'lost.node.minutes'")
        }
    }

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
