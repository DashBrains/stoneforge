package com.dashbrains.stoneforge.cluster

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.HistoryFile
import com.dashbrains.stoneforge.history.LinearizabilityChecker
import com.dashbrains.stoneforge.history.Request
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

private const val FAULT_COUNT = 10

/**
 * Runs nodes in separate processes and stops, kills and freezes them while clients use them. Three of them keep each range.
 * A subclass decides what runs in the processes, so every way to run a node passes the same test.
 *
 * A killed process loses what it holds in memory, but the operating system still writes what the
 * process handed to it. Only `ClusterSimulationTest` covers a machine that loses power.
 */
abstract class ProcessClusterTest(nodeCount: Int = 3) {

    /** A low snapshot count makes a restarted node fetch data instead of log entries now and then. */
    protected val snapshotEntryCount = 200
    protected val ids = (1..nodeCount).map { "n$it" }

    /** Where the ranges start at first. A write of the clients can lie in one of them or cross both. */
    protected val splitKeys = listOf("b", "x").map(Bytes::ofUtf8)

    /** Where the clients split ranges during the whole run. */
    protected val laterSplitKeys = ((1..40).map { if (it % 2 == 0) "a%02d".format(it) else "b%02d".format(it) } + "c").map(Bytes::ofUtf8)
    protected val splitInterval = 40

    /** The first two ranges, each with a key that it keeps through all splits. */
    private val usedRanges = mapOf(1 to Bytes.ofUtf8("a"), 2 to Bytes.ofUtf8("b"))

    @TempDir
    protected lateinit var directory: Path

    private val random = Random()
    private val launched = mutableListOf<NodeProcess>()
    private val running = mutableMapOf<String, NodeProcess>()
    private var historyFileCount = 0

    /** What a process prints once it has closed its node after SIGTERM. */
    protected abstract val stoppedLine: String

    protected abstract fun launchProcess(id: String): NodeProcess

    /** Starts the load. Its calls go to files from [newHistoryPath]. */
    protected abstract fun startClients()

    /** Returns once no client writes anymore. Fails if one hit an error that is not a normal answer of the store. */
    protected abstract fun stopWrites()

    /** Returns whether the store has answered a recorded read of every key that started after [time]. */
    protected abstract fun hasReadEverything(time: Long): Boolean

    /** Returns a new file whose name starts with [owner]. */
    protected fun newHistoryPath(owner: String): Path = directory.resolve("$owner-${historyFileCount++}.history")

    /** Returns the calls recorded so far in the files of [owner], or in all files. */
    protected fun recordedCalls(owner: String = "*"): List<Call> =
        directory.listDirectoryEntries("$owner-*.history").flatMap(HistoryFile::read)

    @AfterEach
    fun killProcesses() = running.values.forEach(NodeProcess::kill)

    @Test
    fun `stays linearizable while processes are stopped, killed and frozen under load`() {
        val start = System.nanoTime()
        ids.forEach(::launch)
        awaitReadOfEverything()
        startClients()

        repeat(FAULT_COUNT, ::causeFault)
        stopWrites()

        // Any two of the nodes that keep a range are a majority, so each pair must know every acknowledged write.
        // A new write could cover up a lost one, so there are none by now.
        for (id in ids) {
            end(id, NodeProcess::kill)
            awaitReadOfEverything()
            launch(id)
        }
        ids.forEach { end(it, NodeProcess::kill) }

        val history = recordedCalls()
        val acknowledged = history.count { it.end != null }
        val applied = history.count(::isAppliedWrite)
        val splits = history.filter { it.request is Request.Split && it.end != null }.map { it.request }.toSet().size
        println("$acknowledged acknowledged calls, $applied applied writes, $splits splits, ${history.size - acknowledged} unknown outcomes, $FAULT_COUNT faults")
        assertTrue(applied > 250, "too few writes succeeded to prove anything: $applied")
        assertTrue(splits > 5, "too few splits succeeded to prove anything: $splits")
        assertTrue(history.all { it.start in start..System.nanoTime() }, "the processes do not share a clock")
        assertTrue(LinearizabilityChecker(splitKeys).isLinearizable(history), "not linearizable:\n${history.sortedBy { it.start }.joinToString("\n")}")
    }

    /** Leaves enough time after each fault for the next leader to serve some calls. */
    private fun causeFault(number: Int) {
        when (number % 5) {
            0, 1 -> restart(ids.random(), NodeProcess::kill)
            2 -> restart(awaitLeader(usedRanges.keys.random())) { it.stop(stoppedLine) }
            3 -> freezeLeader()
            4 -> {
                ids.forEach { end(it, NodeProcess::kill) }
                ids.forEach(::launch)
            }
        }
        Thread.sleep(1_000 + random.nextLong(3_000))
    }

    private fun restart(id: String, how: (NodeProcess) -> Unit) {
        end(id, how)
        Thread.sleep(random.nextLong(3_000))
        launch(id)
    }

    private fun freezeLeader() {
        val (rangeId, key) = usedRanges.entries.random()
        val leaderId = awaitLeader(rangeId)
        val leader = running.getValue(leaderId)
        leader.freeze()
        val freezeTime = System.nanoTime()
        // The clients stop waiting for the frozen leader within nine seconds.
        Thread.sleep(12_000)
        // Without other writes, the old leader could not give an outdated answer.
        await("no write to range $rangeId succeeded while its leader was frozen") {
            recordedCalls().firstOrNull { it.start > freezeTime && isAppliedWriteTo(key, it) }
        }
        // The old leader can lead again soon after it resumes, because the nodes share the ranges out.
        assertNotEquals(leaderId, findLeader(rangeId), "no other node took over")
        val resumeTime = System.nanoTime()
        leader.resume()

        await("a call of the old leader never ended") {
            val calls = recordedCalls(leaderId).filter { it.start in leader.launchTime..resumeTime }
            if (calls.all { it.end != null || it.isOutcomeUnknown }) Unit else null
        }
    }

    private fun isAppliedWrite(call: Call): Boolean = call.request is Request.Apply && call.response == WriteResult.Applied

    private fun isAppliedWriteTo(key: Bytes, call: Call): Boolean =
        isAppliedWrite(call) && (call.request as Request.Apply).write.mutations.any { it.key == key }

    private fun awaitLeader(rangeId: Int): String = await("no node leads range $rangeId") { findLeader(rangeId) }

    /** Returns the node that leads the range now, or `null` if none does. Every leader has a higher term than the one before. */
    private fun findLeader(rangeId: Int): String? {
        val lastTerm = launched.mapNotNull { lastTermLed(it, rangeId) }.maxOrNull() ?: return null

        return running.entries.firstOrNull { (_, process) -> lastTermLed(process, rangeId) == lastTerm }?.key
    }

    private fun lastTermLed(process: NodeProcess, rangeId: Int): Int? =
        Regex("leads range $rangeId in term (\\d+)").findAll(process.text()).lastOrNull()?.groupValues?.get(1)?.toInt()

    private fun awaitReadOfEverything() {
        val time = System.nanoTime()
        await("the store did not recover") { if (hasReadEverything(time)) Unit else null }
    }

    private fun <T : Any> await(problem: String, find: () -> T?): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (System.nanoTime() < deadline) {
            find()?.let { return it }
            Thread.sleep(50)
        }

        fail("$problem:\n${running.values.joinToString("\n") { it.text() }}")
    }

    private fun end(id: String, how: (NodeProcess) -> Unit) {
        val process = running.getValue(id)
        assertTrue(process.process.isAlive, "$id stopped by itself:\n${process.text()}")

        how(process)
        running -= id
    }

    private fun launch(id: String) {
        running[id] = launchProcess(id).also(launched::add)
    }
}
