package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.client.RemoteStore
import com.dashbrains.stoneforge.cluster.NodeProcess
import com.dashbrains.stoneforge.network.localAddresses
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerReplacementTest {

    @TempDir
    lateinit var directory: Path

    private val launched = mutableListOf<NodeProcess>()

    @AfterTest
    fun stopProcesses() = launched.forEach(NodeProcess::kill)

    @Test
    fun `the replacement restores a quorum and the removed founder shuts down on restart`() {
        val founderIds = listOf("n1", "n2", "n3")
        val newId = "n4"
        val nodeIds = founderIds + newId
        val addresses = localAddresses(nodeIds.flatMap { listOf("$it-peer", "$it-client") } + "admin")
        val peers = nodeIds.associateWith { addresses.getValue("$it-peer") }
        val clients = nodeIds.associateWith { addresses.getValue("$it-client") }
        val admin = addresses.getValue("admin")
        val founders = founderIds.associateWith { id ->
            ServerSettings(
                nodeId = id,
                directory = directory,
                members = peers.filterKeys { it in founderIds },
                clientAddress = clients.getValue(id),
                splitKeys = listOf(Bytes.ofUtf8("b"), Bytes.ofUtf8("m")),
                adminAddress = admin.takeIf { id == "n2" },
            )
        }
        val running = founders.mapValues { (_, settings) -> settings.launch().also(launched::add) }
        running.values.forEach { it.awaitLine("server ready") }

        val data = listOf("a", "c", "z").associate { Bytes.ofUtf8(it) to Bytes.ofUtf8("value for $it") }
        RemoteStore(mapOf("n2" to clients.getValue("n2")), timeout = Duration.ofSeconds(25)).use { store ->
            for ((key, value) in data) {
                assertEquals(WriteResult.Applied, store.put(key, value).get(30, TimeUnit.SECONDS))
            }
        }
        running.getValue("n1").kill()

        val newPeer = peers.getValue(newId)
        val replacement = ServerSettings(
            nodeId = newId,
            directory = directory,
            members = mapOf(newId to newPeer),
            clientAddress = clients.getValue(newId),
            joinAddress = peers.getValue("n2"),
        ).launch().also(launched::add)
        replacement.awaitLine("server ready")
        val command = launchServerProgram("replace-node", directory, listOf("replace-node", admin.text, "n1", newId, newPeer.text))
            .also(launched::add)
        assertTrue(command.process.waitFor(90, TimeUnit.SECONDS), "replacement did not finish:\n${command.text()}")
        assertEquals(0, command.process.exitValue(), command.text())
        assertContains(command.text(), "Replacement complete.")

        running.getValue("n3").kill()
        val updated = data.mapValues { (key, value) -> Bytes.of(value.toByteArray() + key.toByteArray()) }
        RemoteStore(mapOf(newId to clients.getValue(newId)), timeout = Duration.ofSeconds(25)).use { store ->
            for ((key, value) in data) {
                assertEquals(value, store.get(key, Consistency.STRONG).get(30, TimeUnit.SECONDS))
                val nextValue = updated.getValue(key)
                assertEquals(WriteResult.Applied, store.put(key, nextValue).get(30, TimeUnit.SECONDS))
                assertEquals(nextValue, store.get(key, Consistency.STRONG).get(30, TimeUnit.SECONDS))
            }
        }

        // The removed node still knows the three founders and needs refusals from at least two.
        founders.getValue("n3").launch().also(launched::add).awaitLine("server ready")
        RemoteStore(mapOf("n3" to clients.getValue("n3")), timeout = Duration.ofSeconds(25)).use { store ->
            for ((key, value) in updated) {
                assertEquals(value, store.get(key, Consistency.STRONG).get(30, TimeUnit.SECONDS))
            }
        }
        val removed = founders.getValue("n1").launch().also(launched::add)
        assertTrue(removed.process.waitFor(30, TimeUnit.SECONDS), "removed node kept running:\n${removed.text()}")
        assertEquals(1, removed.process.exitValue(), removed.text())
        assertContains(removed.text(), "Node n1 was refused by a majority of the current voters")
        assertContains(removed.text(), "Start the machine as a new node with an empty directory and a new ID")
    }
}
