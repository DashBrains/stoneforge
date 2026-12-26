package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.cluster.NodeProcess
import com.dashbrains.stoneforge.cluster.ProcessClusterTest
import com.dashbrains.stoneforge.history.RandomRequests
import com.dashbrains.stoneforge.network.localAddresses
import java.util.Random
import kotlin.io.path.createFile

private const val STOP_WRITES_FILE = "stop-writes"

/** Runs three applications that each have a node inside. Their own calls are the load. */
class EmbeddedClusterTest : ProcessClusterTest() {

    override val stoppedLine = "node closed"

    private val members = localAddresses(ids)
    private val everything = RandomRequests(Random(), splitKeys = splitKeys).readEverything
    private val processes = mutableMapOf<String, NodeProcess>()

    override fun launchProcess(id: String): NodeProcess = NodeProcess.launch(
        name = id,
        javaHome = System.getProperty("java.home"),
        classpath = System.getProperty("java.class.path"),
        mainClass = EmbeddingApplication::class.java.name,
        arguments = listOf(
            id,
            "${directory.resolve("$id-data")}",
            "${newHistoryPath(id)}",
            "$snapshotEntryCount",
            "${directory.resolve(STOP_WRITES_FILE)}",
            splitKeys.joinToString(",") { it.toByteArray().decodeToString() },
        ) + members.map { (member, address) -> "$member=${address.hostString}:${address.port}" },
        directory = directory,
    ).also { processes[id] = it }

    /** The applications start their own load, and end if a call fails in an unexpected way. */
    override fun startClients() = Unit

    override fun stopWrites() {
        directory.resolve(STOP_WRITES_FILE).createFile()

        for (process in processes.values) {
            repeat(EmbeddingApplication.CLIENT_COUNT) { process.awaitLine("client $it stopped writing") }
        }
    }

    /** Every client reads all keys now and then. */
    override fun hasReadEverything(time: Long): Boolean {
        val answered = recordedCalls().filter { it.start > time && it.end != null }.map { it.request }.toSet()

        return answered.containsAll(everything)
    }
}
