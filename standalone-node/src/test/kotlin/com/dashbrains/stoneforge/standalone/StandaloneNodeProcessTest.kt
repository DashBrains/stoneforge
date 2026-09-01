package com.dashbrains.stoneforge.standalone

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Real OS-process-level tests for the standalone entrypoint's lifecycle. Launches the
 * actual built classpath as a subprocess rather than calling main() in-process,
 * because the behavior under test — signal-triggered shutdown-hook handling and file
 * locking across process boundaries — is only meaningful across real process
 * boundaries; an in-process call could not exercise either.
 *
 * A process's stdout is redirected straight to a file on disk rather than read through
 * `Process.getInputStream()`. Reading a live process's stdout pipe races the JDK's own
 * handling of that stream around process exit — on this JDK, once the process is
 * reaped, the stream can be closed (or drained of not-yet-read buffered lines) out from
 * under a concurrent reader, silently losing output written right before the process
 * died. A plain file has none of that lifecycle, so polling its contents is reliable
 * both before and after the process exits.
 */
class StandaloneNodeProcessTest {

    private val javaBinary =
        File(System.getProperty("stoneforge.test.javaHome"), "bin/java").absolutePath
    private val mainClasspath = System.getProperty("stoneforge.test.mainClasspath")

    private fun launch(configPath: Path, outputFile: File): Process =
        ProcessBuilder(
            javaBinary,
            "-cp",
            mainClasspath,
            "com.dashbrains.stoneforge.standalone.MainKt",
            configPath.toString(),
        )
            .redirectErrorStream(true)
            .redirectOutput(outputFile)
            .start()

    private fun writeConfig(dir: Path, nodeId: String, dataDir: Path): Path {
        val configPath = dir.resolve("node-$nodeId.properties")
        configPath.writeText("node.id=$nodeId\ndata.dir=$dataDir\n")
        return configPath
    }

    private fun awaitLine(outputFile: File, timeoutSeconds: Long = 30, predicate: (String) -> Boolean): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        var lastSeen: List<String> = emptyList()
        while (System.nanoTime() < deadline) {
            lastSeen = if (outputFile.exists()) outputFile.readLines() else emptyList()
            lastSeen.firstOrNull(predicate)?.let { return it }
            Thread.sleep(50)
        }
        fail("timed out waiting for expected process output; captured so far: $lastSeen")
    }

    @Test
    fun `starts, logs structured output, and shuts down cleanly on SIGTERM`() {
        val workDir = Files.createTempDirectory("stoneforge-node-test")
        val dataDir = workDir.resolve("data")
        val configPath = writeConfig(workDir, "node-a", dataDir)
        val outputFile = workDir.resolve("stdout.log").toFile()

        val process = launch(configPath, outputFile)
        try {
            val readyLine = awaitLine(outputFile) { it.contains("\"message\":\"standalone node ready\"") }
            assertTrue(readyLine.contains("\"nodeId\":\"node-a\""), "expected structured JSON output carrying nodeId: $readyLine")
            assertTrue(Files.exists(dataDir.resolve("LOCK")), "expected a LOCK file in the data directory")

            process.destroy() // Process.destroy() sends SIGTERM on POSIX systems.
            val exited = process.waitFor(30, TimeUnit.SECONDS)
            assertTrue(exited, "process did not exit within timeout")

            // A JVM that handles SIGTERM gracefully via a shutdown hook conventionally
            // exits with status 128+signal (143 for SIGTERM = 15), not 0 -- that's
            // standard JVM/POSIX behavior when termination originates from a caught
            // signal, not a bug. Exit code 0 would only happen if the application
            // called System.exit(0) itself, which isn't what "handled the signal and
            // cleaned up" requires. What actually proves a clean shutdown is that the
            // hook's own cleanup sequence ran to completion, which the log lines show.
            assertTrue(process.exitValue() == 143, "expected the conventional SIGTERM-handled exit code, got ${process.exitValue()}")

            awaitLine(outputFile) { it.contains("\"message\":\"shutdown signal received, draining\"") }
            awaitLine(outputFile) { it.contains("\"message\":\"standalone node stopped cleanly\"") }
            assertTrue(Files.exists(dataDir.resolve("LOCK")), "LOCK file should still exist (never deleted, only unlocked)")
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `rejects a second process opening the same data directory`() {
        val workDir = Files.createTempDirectory("stoneforge-node-test")
        val dataDir = workDir.resolve("data")
        val configA = writeConfig(workDir, "node-a", dataDir)
        val configB = writeConfig(workDir, "node-b", dataDir)
        val outputA = workDir.resolve("stdout-a.log").toFile()
        val outputB = workDir.resolve("stdout-b.log").toFile()

        val first = launch(configA, outputA)
        try {
            awaitLine(outputA) { it.contains("\"message\":\"standalone node ready\"") }

            val second = launch(configB, outputB)
            val secondExited = second.waitFor(30, TimeUnit.SECONDS)
            assertTrue(secondExited, "second process did not exit within timeout")
            assertNotEquals(0, second.exitValue(), "expected the second process to fail to start")

            first.destroy()
            first.waitFor(30, TimeUnit.SECONDS)
        } finally {
            first.destroyForcibly()
        }
    }
}
