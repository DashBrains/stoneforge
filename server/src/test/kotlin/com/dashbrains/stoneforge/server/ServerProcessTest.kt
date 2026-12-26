package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.storage.NodeDatabase
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Runs the server as a real process, because signals and file locks only behave normally across processes. */
class ServerProcessTest {

    @TempDir
    lateinit var directory: Path

    private val processes = mutableListOf<Process>()

    @AfterTest
    fun stopProcesses() = processes.forEach { it.destroyForcibly().waitFor() }

    @Test
    fun `logs structured output and closes its database on SIGTERM`() {
        val server = launch("a")
        val readyLine = server.awaitLine("server ready")
        assertContains(readyLine, "\"nodeId\":\"a\"")
        assertContains(readyLine, "\"formattedMessage\":\"server ready, dataDir=")

        server.process.destroy()

        assertTrue(server.process.waitFor(30, TimeUnit.SECONDS), "the server did not stop")
        assertEquals(143, server.process.exitValue(), "a JVM stopped by SIGTERM exits with 128 + 15")
        server.awaitLine("server stopped")
    }

    @Test
    fun `refuses a data directory that another server holds`() {
        launch("a").awaitLine("server ready")

        assertRefused(launch("b"))
    }

    @Test
    fun `a rejected open inside the owning process does not release the directory`() {
        NodeDatabase.open(dataDir.resolve("db")).use {
            assertFails { NodeDatabase.open(dataDir.resolve("db")) }

            assertRefused(launch("b"))
        }
    }

    private val dataDir: Path get() = directory.resolve("data")

    private class Server(val process: Process, private val output: Path) {

        fun awaitLine(text: String): String {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (System.nanoTime() < deadline) {
                output.readText().lines().firstOrNull { text in it }?.let { return it }
                Thread.sleep(20)
            }

            fail("no line containing '$text' in:\n${output.readText()}")
        }

        fun text(): String = output.readText()
    }

    private fun assertRefused(server: Server) {
        assertTrue(server.process.waitFor(30, TimeUnit.SECONDS), "the server kept running")
        assertNotEquals(0, server.process.exitValue())
        assertContains(server.text(), "lock", ignoreCase = true)
    }

    private fun launch(nodeId: String): Server {
        val config = directory.resolve("$nodeId.properties").apply { writeText("node.id=$nodeId\ndata.dir=$dataDir\n") }
        val output = directory.resolve("$nodeId.log")
        val process = ProcessBuilder(
            File(System.getProperty("stoneforge.test.javaHome"), "bin/java").path,
            "-cp", System.getProperty("stoneforge.test.mainClasspath"),
            "com.dashbrains.stoneforge.server.MainKt", config.toString(),
        ).redirectErrorStream(true).redirectOutput(output.toFile()).start()
        processes += process

        return Server(process, output)
    }
}
