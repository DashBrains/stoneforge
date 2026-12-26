package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.client.RemoteStore
import com.dashbrains.stoneforge.history.LinearizabilityChecker
import com.dashbrains.stoneforge.history.RandomRequests
import com.dashbrains.stoneforge.network.localAddresses
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

private const val CLIENT_COUNT = 4
private const val FAULT_COUNT = 10

/**
 * Runs three server processes and kills them while clients use them. A killed process loses what it
 * holds in memory, but the operating system still writes what the process handed to it. Only
 * `ClusterSimulationTest` covers a machine that loses power.
 */
class ServerClusterTest {

    @TempDir
    lateinit var directory: Path

    private val ids = listOf("n1", "n2", "n3")
    private val addresses = localAddresses(ids + ids.map { "$it-client" })
    private val clientAddresses = ids.associateWith { addresses.getValue("$it-client") }
    private val members = addresses.filterKeys { it in ids }
    private val stores = List(CLIENT_COUNT) { RemoteStore(clientAddresses, timeout = Duration.ofSeconds(2)) }
    private val nodeStores = clientAddresses.mapValues { (id, address) -> RemoteStore(mapOf(id to address), timeout = Duration.ofMillis(500)) }
    private val random = Random()
    private val running = mutableMapOf<String, ServerProcess>()

    @AfterTest
    fun stop() {
        (stores + nodeStores.values).forEach(RemoteStore::close)
        running.values.forEach(ServerProcess::kill)
    }

    @Test
    fun `stays linearizable while processes are killed and frozen under load`() {
        ids.forEach(::launch)
        val requests = RandomRequests(random)
        val clients = stores.map { RecordingClient(it, requests) }
        val threads = Executors.newFixedThreadPool(CLIENT_COUNT)
        val isStopping = AtomicBoolean()

        try {
            clients.first().readEverything()
            val load = clients.map { client ->
                threads.submit {
                    while (!isStopping.get()) {
                        client.issueRandomCall()
                        Thread.sleep(random.nextLong(20))
                    }
                }
            }

            repeat(FAULT_COUNT) { number -> causeFault(number, clients) }
            isStopping.set(true)
            // Fails if a client hit an error that is not a normal answer of the store.
            load.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            threads.shutdownNow()
        }

        // Any two nodes are a majority, so each pair must know every acknowledged write.
        for (id in ids) {
            kill(id)
            clients.first().readEverything()
            launch(id)
        }

        val history = clients.flatMap { it.history }
        val acknowledged = history.count { it.end != null }
        println("$acknowledged acknowledged calls, ${history.size - acknowledged} unknown outcomes, $FAULT_COUNT faults")
        assertTrue(acknowledged > 500, "too few calls succeeded to prove anything: $acknowledged")
        assertTrue(LinearizabilityChecker.isLinearizable(history), "not linearizable:\n${history.sortedBy { it.start }.joinToString("\n")}")
    }

    /** Leaves enough time after each fault for the next leader to serve some calls. */
    private fun causeFault(number: Int, clients: List<RecordingClient>) {
        when (number % 5) {
            0, 1, 2 -> ids.random().let { id ->
                kill(id)
                Thread.sleep(random.nextLong(3_000))
                launch(id)
            }
            3 -> running.getValue(awaitLeader()).let { server ->
                server.freeze()
                // The clients stop waiting for the frozen leader within two seconds.
                Thread.sleep(2_500)
                val before = clients.sumOf { it.answerCount }
                Thread.sleep(5_500)
                val answers = clients.sumOf { it.answerCount } - before
                server.resume()

                // Without other writes, a late answer of the old leader could not be wrong.
                assertTrue(answers > 0, "no node replaced the frozen leader")
            }
            4 -> {
                ids.forEach(::kill)
                ids.forEach(::launch)
            }
        }
        Thread.sleep(1_000 + random.nextLong(3_000))
    }

    /** Only the leader answers a read. */
    private fun awaitLeader(): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            ids.firstOrNull { id -> runCatching { nodeStores.getValue(id).get(Bytes.EMPTY).get() }.isSuccess }?.let { return it }
        }

        fail("no node leads")
    }

    private fun kill(id: String) {
        val server = checkNotNull(running.remove(id))
        assertTrue(server.process.isAlive, "$id stopped by itself:\n${server.text()}")
        server.kill()
    }

    /** The low snapshot count makes a restarted node fetch data instead of log entries now and then. */
    private fun launch(id: String) {
        running[id] = ServerSettings(id, directory, members, clientAddresses.getValue(id), snapshotEntryCount = 200).launch()
    }
}
