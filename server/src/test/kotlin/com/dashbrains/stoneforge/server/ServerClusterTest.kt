package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.client.RemoteStore
import com.dashbrains.stoneforge.cluster.NodeProcess
import com.dashbrains.stoneforge.cluster.ProcessClusterTest
import com.dashbrains.stoneforge.history.HistoryFile
import com.dashbrains.stoneforge.history.RandomRequests
import com.dashbrains.stoneforge.history.RecordingClient
import com.dashbrains.stoneforge.network.localAddresses
import org.junit.jupiter.api.AfterEach
import java.time.Duration
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val CLIENT_COUNT = 4

/** Runs three servers. The clients live in the test process and connect over the network. */
class ServerClusterTest : ProcessClusterTest() {

    override val stoppedLine = "server stopped"

    private val addresses = localAddresses(ids + ids.map { "$it-client" })
    private val clientAddresses = ids.associateWith { addresses.getValue("$it-client") }
    private val stores = List(CLIENT_COUNT) { RemoteStore(clientAddresses, timeout = Duration.ofSeconds(2)) }
    private val nodeStores = clientAddresses.mapValues { (id, address) -> RemoteStore(mapOf(id to address), timeout = Duration.ofMillis(500)) }

    private val random = Random()
    private val clients by lazy {
        val history = HistoryFile(newHistoryPath("clients"))
        val requests = RandomRequests(random)
        stores.map { RecordingClient(it, requests, history) }
    }
    private val threads = Executors.newFixedThreadPool(CLIENT_COUNT)
    private val isStopping = AtomicBoolean()
    private var load = emptyList<Future<*>>()

    @AfterEach
    fun closeStores() {
        isStopping.set(true)
        threads.shutdown()
        (stores + nodeStores.values).forEach(RemoteStore::close)
    }

    override fun launchProcess(id: String): NodeProcess =
        ServerSettings(id, directory, addresses.filterKeys { it in ids }, clientAddresses.getValue(id), snapshotEntryCount = snapshotEntryCount).launch()

    override fun startClients() {
        load = clients.map { client ->
            threads.submit {
                while (!isStopping.get()) {
                    client.issueRandomCall()
                    Thread.sleep(random.nextLong(20))
                }
            }
        }
    }

    override fun stopWrites() {
        isStopping.set(true)
        load.forEach { it.get(30, TimeUnit.SECONDS) }
    }

    /** Only the leader answers a read. */
    override fun findLeader(): String? =
        ids.firstOrNull { id -> runCatching { nodeStores.getValue(id).get(Bytes.EMPTY).get() }.isSuccess }

    override fun hasReadEverything(time: Long): Boolean = clients.first().readEverything()
}
