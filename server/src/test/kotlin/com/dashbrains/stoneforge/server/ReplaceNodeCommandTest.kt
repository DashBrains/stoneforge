package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.cluster.NodeProcess
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReplaceNodeCommandTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `prints the resume instructions, progress and success on stdout`() {
        withAdmin({ _, _, _, report ->
            report("Adding the new node.")
            report("Promoting the new node.")
            CompletableFuture.completedFuture(Unit)
        }) { address ->
            val result = runCommand(address.text, "old", "new", "localhost:9001")

            assertEquals(0, result.code)
            assertEquals(
                listOf(
                    "Replacing old with new. If this command stops early, run it again to continue.",
                    "Adding the new node.",
                    "Promoting the new node.",
                    "Replacement complete.",
                ),
                result.stdout,
            )
            assertEquals(emptyList(), result.stderr)
        }
    }

    @Test
    fun `prints one error line and exits with one after a replacement failure`() {
        withAdmin({ _, _, _, report ->
            report("Adding the new node.")
            CompletableFuture.failedFuture(IllegalStateException("Replacement refused.\nUse a new ID."))
        }) { address ->
            val result = runCommand(address.text, "old", "new", "localhost:9001")

            assertEquals(1, result.code)
            assertEquals(
                listOf("Replacing old with new. If this command stops early, run it again to continue.", "Adding the new node."),
                result.stdout,
            )
            assertEquals(listOf("Replacement failed: Replacement refused. Use a new ID."), result.stderr)
        }
    }

    @Test
    fun `prints usage and exits with two for a missing argument or invalid address`() {
        for (args in listOf(
            arrayOf("localhost:9000", "old", "new"),
            arrayOf("localhost", "old", "new", "localhost:9001"),
            arrayOf("localhost:9000", "old", "new", "localhost:99999"),
            arrayOf("localhost:9000", "old", "", "localhost:9001"),
        )) {
            val result = runCommand(*args)

            assertEquals(2, result.code)
            assertEquals(emptyList(), result.stdout)
            assertContains(result.stderr, "Usage: server replace-node <admin host:port> <dead id> <new id> <new host:port>")
        }
    }

    @Test
    fun `the command exits when the admin connection goes silent`() {
        val admin = launchAdmin()
        try {
            val port = admin.awaitLine("admin ready on ").substringAfterLast(' ')
            val command = launchServerProgram(
                name = "replace-node",
                directory = directory,
                arguments = listOf("replace-node", "127.0.0.1:$port", "old", "new", "localhost:9001"),
            )
            try {
                command.awaitLine("Waiting for the new node to catch up.")
                admin.freeze()

                assertTrue(command.process.waitFor(40, TimeUnit.SECONDS), "command did not exit:\n${command.text()}")
                assertEquals(1, command.process.exitValue(), command.text())
                val lines = command.text().trimEnd().lines()
                assertEquals(3, lines.size, command.text())
                assertContains(lines.last(), "Replacement failed:")
            } finally {
                command.kill()
            }
        } finally {
            admin.kill()
        }
    }

    @Test
    fun `the command exits when something else listens at the admin address`() = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { silent ->
        val result = runCommand("127.0.0.1:${silent.localPort}", "old", "new", "localhost:9001")

        assertEquals(1, result.code)
        assertContains(result.stderr.single(), "did not answer within")
    }

    private fun launchAdmin(): NodeProcess {
        val mainClasspath = System.getProperty("stoneforge.test.mainClasspath")
        val testClasses = Path.of(PendingAdmin::class.java.protectionDomain.codeSource.location.toURI())

        return NodeProcess.launch(
            name = "admin",
            javaHome = System.getProperty("stoneforge.test.javaHome"),
            classpath = "$mainClasspath${File.pathSeparator}$testClasses",
            mainClass = PendingAdmin::class.java.name,
            arguments = emptyList(),
            directory = directory,
        )
    }

    private fun runCommand(vararg args: String): Output {
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val code = runReplaceNode(args.asList(), PrintStream(stdout, true, Charsets.UTF_8), PrintStream(stderr, true, Charsets.UTF_8))

        return Output(
            code = code,
            stdout = stdout.toString(Charsets.UTF_8).trimEnd().lines().filter(String::isNotEmpty),
            stderr = stderr.toString(Charsets.UTF_8).trimEnd().lines().filter(String::isNotEmpty),
        )
    }

    private data class Output(val code: Int, val stdout: List<String>, val stderr: List<String>)

    private object PendingAdmin {
        @JvmStatic
        fun main(args: Array<String>) {
            val server = serveAdmin(InetSocketAddress("127.0.0.1", 0)) { _, _, _, report ->
                report("Waiting for the new node to catch up.")
                CompletableFuture<Unit>()
            }
            println("admin ready on ${server.port}")

            server.awaitTermination()
        }
    }
}
