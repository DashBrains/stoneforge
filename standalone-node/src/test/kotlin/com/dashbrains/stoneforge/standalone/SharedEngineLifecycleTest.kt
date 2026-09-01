package com.dashbrains.stoneforge.standalone

import com.dashbrains.stoneforge.clientapi.local.LocalEngine
import com.dashbrains.stoneforge.clientapi.local.LocalEngineConfig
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
 * T0001-04 acceptance check: "embedded and standalone profiles are exercised against
 * the same engine behavior in a shared test." The embedded (client-api's LocalEngine)
 * and standalone (this module's Main.kt) profiles each hold their own
 * DataDirectoryLock implementation — deliberately independent per-packaging-adapter
 * copies, per T0001-03's implementation notes — but both ultimately take a real
 * OS-level advisory lock on the same `LOCK` file path via `FileChannel.tryLock()`.
 * That lock is enforced by the operating system across processes regardless of which
 * JVM class requested it, so a lock held by an in-process LocalEngine genuinely blocks
 * a standalone-node subprocess from opening the same directory, and vice versa. That
 * cross-process, cross-implementation enforcement is the proof that both profiles
 * share one engine behavior rather than two coincidentally similar implementations.
 */
class SharedEngineLifecycleTest {

    private val javaBinary =
        File(System.getProperty("stoneforge.test.javaHome"), "bin/java").absolutePath
    private val mainClasspath = System.getProperty("stoneforge.test.mainClasspath")

    private fun launchStandalone(configPath: Path, outputFile: File): Process =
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

    private fun awaitLine(outputFile: File, timeoutSeconds: Long = 30, predicate: (String) -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        var lastSeen: List<String> = emptyList()
        while (System.nanoTime() < deadline) {
            lastSeen = if (outputFile.exists()) outputFile.readLines() else emptyList()
            if (lastSeen.any(predicate)) return
            Thread.sleep(50)
        }
        fail("timed out waiting for expected process output; captured so far: $lastSeen")
    }

    @Test
    fun `an embedded engine's data-directory lock blocks a standalone node from opening the same directory`() {
        val workDir = Files.createTempDirectory("stoneforge-shared-lifecycle-test")
        val dataDir = workDir.resolve("data")

        val embedded = LocalEngine.start(LocalEngineConfig(nodeId = "embedded-a", dataDir = dataDir))
        try {
            assertTrue(Files.exists(dataDir.resolve("LOCK")))

            val configPath = writeConfig(workDir, "standalone-a", dataDir)
            val outputFile = workDir.resolve("stdout-rejected.log").toFile()
            val standaloneAttempt = launchStandalone(configPath, outputFile)
            try {
                val exited = standaloneAttempt.waitFor(30, TimeUnit.SECONDS)
                assertTrue(exited, "standalone process did not exit within timeout")
                assertNotEquals(
                    0,
                    standaloneAttempt.exitValue(),
                    "standalone node must be rejected while the embedded engine still holds the lock",
                )
            } finally {
                standaloneAttempt.destroyForcibly()
            }
        } finally {
            embedded.close()
        }
    }

    @Test
    fun `a standalone node's data-directory lock blocks an embedded engine from opening the same directory`() {
        val workDir = Files.createTempDirectory("stoneforge-shared-lifecycle-test")
        val dataDir = workDir.resolve("data")
        val configPath = writeConfig(workDir, "standalone-a", dataDir)
        val outputFile = workDir.resolve("stdout.log").toFile()

        val standalone = launchStandalone(configPath, outputFile)
        try {
            awaitLine(outputFile) { it.contains("\"message\":\"standalone node ready\"") }
            assertTrue(Files.exists(dataDir.resolve("LOCK")))

            assertFailsAsEmbeddedRejection(dataDir)
        } finally {
            standalone.destroy()
            standalone.waitFor(30, TimeUnit.SECONDS)
            standalone.destroyForcibly()
        }
    }

    private fun assertFailsAsEmbeddedRejection(dataDir: Path) {
        try {
            LocalEngine.start(LocalEngineConfig(nodeId = "embedded-a", dataDir = dataDir))
            fail("expected the embedded engine to be rejected while the standalone node still holds the lock")
        } catch (e: IllegalStateException) {
            // expected: the same lock contract both profiles honor
        }
    }
}
