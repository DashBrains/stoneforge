package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.client.RemoteStore
import com.dashbrains.stoneforge.network.localAddresses
import com.dashbrains.stoneforge.storage.NodeDatabase
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Runs the server as a real process, because signals and file locks only behave normally across processes. */
class ServerProcessTest {

    @TempDir
    lateinit var directory: Path

    private lateinit var clientAddress: InetSocketAddress
    private val launched = mutableListOf<ServerProcess>()
    private val dataDirectory: Path get() = directory.resolve("data")

    @AfterTest
    fun stopProcesses() = launched.forEach(ServerProcess::kill)

    @Test
    fun `serves clients, logs structured output and stops cleanly on SIGTERM`() {
        val server = launch("a")
        val readyLine = server.awaitLine("server ready")
        assertContains(readyLine, "\"nodeId\":\"a\"")
        assertContains(readyLine, "\"formattedMessage\":\"server ready, dataDir=")

        RemoteStore(mapOf("a" to clientAddress)).use { store ->
            val key = Bytes.ofUtf8("key")
            assertEquals(WriteResult.Applied, store.put(key, Bytes.EMPTY).get(30, TimeUnit.SECONDS))
            assertEquals(Bytes.EMPTY, store.get(key).get(30, TimeUnit.SECONDS))
        }
        server.process.destroy()

        assertTrue(server.process.waitFor(30, TimeUnit.SECONDS), "the server did not stop")
        assertEquals(143, server.process.exitValue(), "a JVM stopped by SIGTERM exits with 128 + 15")
        server.awaitLine("server stopped")
    }

    @Test
    fun `refuses a data directory that another server holds`() {
        launch("a").awaitLine("server ready")

        assertRefused(launch("b"))
    }

    @Test
    fun `a rejected open inside the owning process does not release the directory`() {
        NodeDatabase.open(dataDirectory).use {
            assertFails { NodeDatabase.open(dataDirectory) }

            assertRefused(launch("b"))
        }
    }

    @Test
    fun `names the config key that is wrong`() {
        val valid = "node.id=a\ndata.dir=x\nclient.address=localhost:7000\nmember.a=localhost:7001\n"
        val config = directory.resolve("node.properties")
        config.writeText(valid)
        assertEquals(setOf("a"), ServerConfig.load(config).node.members.keys)

        val mistakes = mapOf(
            "data.dir=" to "data.dir",
            "client.address=localhost" to "client.address",
            "member.a=localhost:99999" to "member.a",
            "snapshot.entries=many" to "snapshot.entries",
            "node.id=b" to "node b is not one of the members",
        )
        for ((line, expected) in mistakes) {
            config.writeText("$valid$line\n")
            val failure = assertFailsWith<IllegalArgumentException> { ServerConfig.load(config) }
            assertContains(checkNotNull(failure.message), expected)
        }
    }

    private fun assertRefused(server: ServerProcess) {
        assertTrue(server.process.waitFor(30, TimeUnit.SECONDS), "the server kept running")
        assertNotEquals(0, server.process.exitValue())
        assertContains(server.text(), "lock", ignoreCase = true)
    }

    private fun launch(nodeId: String): ServerProcess {
        val addresses = localAddresses(listOf("member", "client"))
        clientAddress = addresses.getValue("client")

        return ServerSettings(nodeId, directory, mapOf(nodeId to addresses.getValue("member")), clientAddress, dataDirectory)
            .launch()
            .also(launched::add)
    }
}
