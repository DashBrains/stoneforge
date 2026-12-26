package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.history.HistoryFile
import com.dashbrains.stoneforge.history.RandomRequests
import com.dashbrains.stoneforge.history.RecordingClient
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.io.path.exists

/**
 * An application that runs a node inside its own process and uses it without a network connection.
 * If the process is killed, its calls end with it.
 */
object EmbeddingApplication {

    const val CLIENT_COUNT = 2

    /**
     * Takes the node ID, the data directory, the history file, the snapshot entry count, the file
     * whose existence ends all writes, the split keys separated by commas, the keys where the clients
     * split later, how many requests there are to one split, and one `id=host:port` for each member.
     */
    @JvmStatic
    fun main(arguments: Array<String>) {
        val (nodeId, dataDirectory, historyPath, snapshotEntryCount, stopWritesPath) = arguments
        val members = arguments.drop(8).associate { member ->
            val (id, host, port) = member.split("=", ":")
            id to InetSocketAddress(host, port.toInt())
        }

        val splitKeys = arguments[5].split(",").map(Bytes::ofUtf8)

        val node = StoneforgeNode.start(NodeOptions(nodeId, members, Path.of(dataDirectory), snapshotEntryCount.toInt(), splitKeys = splitKeys))
        val isClosing = AtomicBoolean()
        node.stopped.thenRun { if (!isClosing.get()) fail(IllegalStateException("the node stopped by itself")) }
        Runtime.getRuntime().addShutdownHook(
            Thread {
                isClosing.set(true)
                node.close()
                println("node closed")
            },
        )

        val history = HistoryFile(Path.of(historyPath))
        // Each value names its process, so a read shows which write it saw.
        val requests = RandomRequests(Random(), valuePrefix = "${Path.of(historyPath).fileName}-", arguments[6].split(",").map(Bytes::ofUtf8), arguments[7].toInt())
        repeat(CLIENT_COUNT) { number ->
            thread {
                try {
                    val client = RecordingClient(node, requests, history)
                    while (!Path.of(stopWritesPath).exists()) client.issueCalls()

                    println("client $number stopped writing")
                    while (true) client.pauseAfter { readEverything() }
                } catch (failure: Throwable) {
                    fail(failure)
                }
            }
        }
    }

    /** Shows first whether the node knows every write, and again after each failed call. */
    private fun RecordingClient.issueCalls() {
        var isAnswered = pauseAfter { readEverything() }
        var remaining = 50

        while (isAnswered && remaining-- > 0) isAnswered = pauseAfter { issueRandomCall() }
    }

    private fun RecordingClient.pauseAfter(call: RecordingClient.() -> Boolean): Boolean {
        val isAnswered = call()
        Thread.sleep(ThreadLocalRandom.current().nextLong(20))

        return isAnswered
    }

    /** Ends the process, which shows the test that the store did something it does not promise. */
    private fun fail(failure: Throwable) {
        failure.printStackTrace()
        Runtime.getRuntime().halt(1)
    }
}
