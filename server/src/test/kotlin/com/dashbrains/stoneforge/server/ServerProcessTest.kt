package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.client.RemoteStore
import com.dashbrains.stoneforge.cluster.NodeProcess
import com.dashbrains.stoneforge.network.localAddresses
import com.dashbrains.stoneforge.server.admin.proto.ReplaceNodeRequest
import com.dashbrains.stoneforge.storage.NodeDatabase
import io.grpc.Status
import io.grpc.StatusRuntimeException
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
    private lateinit var peerAddress: InetSocketAddress
    private val launched = mutableListOf<NodeProcess>()
    private val dataDirectory: Path get() = directory.resolve("data")

    @AfterTest
    fun stopProcesses() = launched.forEach(NodeProcess::kill)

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

        server.stop(lastLine = "server stopped")
    }

    @Test
    fun `leaves admin off when there is no admin address`() {
        launch("a").awaitLine("server ready")
        val request = ReplaceNodeRequest.getDefaultInstance()

        for (address in listOf(clientAddress, peerAddress)) {
            withStub(address) { stub ->
                val failure = assertFailsWith<StatusRuntimeException> { stub.replaceNode(request).hasNext() }

                assertEquals(Status.Code.UNIMPLEMENTED, failure.status.code)
            }
        }
    }

    @Test
    fun `serves admin on its own port and closes it with the server`() {
        val addresses = localAddresses(listOf("admin", "peer", "client"))
        val adminAddress = addresses.getValue("admin")
        val server = ServerSettings(
            nodeId = "a",
            directory = directory,
            members = mapOf("a" to addresses.getValue("peer")),
            clientAddress = addresses.getValue("client"),
            adminAddress = adminAddress,
        ).launch().also(launched::add)
        server.awaitLine("server ready")
        val request = ReplaceNodeRequest.getDefaultInstance()

        withStub(adminAddress) { stub ->
            val failure = assertFailsWith<StatusRuntimeException> { stub.replaceNode(request).hasNext() }
            assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
        }
        withStub(addresses.getValue("client")) { stub ->
            val failure = assertFailsWith<StatusRuntimeException> { stub.replaceNode(request).hasNext() }
            assertEquals(Status.Code.UNIMPLEMENTED, failure.status.code)
        }

        server.stop(lastLine = "server stopped")
        withStub(adminAddress) { stub ->
            val failure = assertFailsWith<StatusRuntimeException> { stub.replaceNode(request).hasNext() }
            assertEquals(Status.Code.UNAVAILABLE, failure.status.code)
        }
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
            "split.keys=0x0g" to "split.keys",
            "split.keys=a,,b" to "split.keys",
            "split.keys=\\u00e9" to "split.keys",
            "split.keys=b,a" to "split keys",
            "split.keys=a,0x61" to "split keys",
            "node.id=b" to "node b is not one of the members",
        )
        for ((line, expected) in mistakes) {
            config.writeText("$valid$line\n")
            val failure = assertFailsWith<IllegalArgumentException> { ServerConfig.load(config) }
            assertContains(checkNotNull(failure.message), expected)
        }
    }

    @Test
    fun `reads split keys as text and as hexadecimal`() {
        val config = directory.resolve("node.properties")
        config.writeText("node.id=a\ndata.dir=x\nclient.address=localhost:7000\nmember.a=localhost:7001\nsplit.keys=0x00ff, b,c d\n")

        val expected = listOf(Bytes.of(byteArrayOf(0, -1)), Bytes.ofUtf8("b"), Bytes.ofUtf8("c d"))
        assertEquals(expected, ServerConfig.load(config).node.splitKeys)
    }

    private fun assertRefused(server: NodeProcess) {
        assertTrue(server.process.waitFor(30, TimeUnit.SECONDS), "the server kept running")
        assertNotEquals(0, server.process.exitValue())
        assertContains(server.text(), "lock", ignoreCase = true)
    }

    private fun launch(nodeId: String): NodeProcess {
        val addresses = localAddresses(listOf("member", "client"))
        clientAddress = addresses.getValue("client")
        peerAddress = addresses.getValue("member")

        return ServerSettings(nodeId, directory, mapOf(nodeId to peerAddress), clientAddress, dataDirectory)
            .launch()
            .also(launched::add)
    }
}
