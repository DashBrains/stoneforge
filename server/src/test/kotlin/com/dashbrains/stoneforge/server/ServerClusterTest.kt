package com.dashbrains.stoneforge.server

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

/** Every server keeps every range. */
class ServerClusterTest : ServerProcessesTest(nodeCount = 3)

/** Three of five servers keep each range, so most servers pass on some of the calls. */
class PartialServerClusterTest : ServerProcessesTest(nodeCount = 5)

/** The clients live in the test process and connect to the servers over the network. */
abstract class ServerProcessesTest(nodeCount: Int) : ProcessClusterTest(nodeCount) {

    override val stoppedLine = "server stopped"

    private val addresses = localAddresses(ids + ids.map { "$it-client" })
    private val clientAddresses = ids.associateWith { addresses.getValue("$it-client") }

    /** Each client prefers another server, so most calls reach a server that does not lead. */
    private val stores = List(CLIENT_COUNT) { number ->
        val order = List(ids.size) { ids[(number + it) % ids.size] }
        RemoteStore(order.associateWith(clientAddresses::getValue), timeout = Duration.ofSeconds(9))
    }

    private val random = Random()
    private val clients by lazy {
        val history = HistoryFile(newHistoryPath("clients"))
        val requests = RandomRequests(random, splitKeys = laterSplitKeys, splitInterval = splitInterval)
        stores.map { RecordingClient(it, requests, history) }
    }
    private val threads = Executors.newFixedThreadPool(CLIENT_COUNT)
    private val isStopping = AtomicBoolean()
    private var load = emptyList<Future<*>>()

    @AfterEach
    fun closeStores() {
        isStopping.set(true)
        threads.shutdown()
        stores.forEach(RemoteStore::close)
    }

    override fun launchProcess(id: String): NodeProcess =
        ServerSettings(id, directory, addresses.filterKeys { it in ids }, clientAddresses.getValue(id), snapshotEntryCount = snapshotEntryCount, splitKeys = splitKeys).launch()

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

    override fun hasReadEverything(time: Long): Boolean = clients.first().readEverything()
}
