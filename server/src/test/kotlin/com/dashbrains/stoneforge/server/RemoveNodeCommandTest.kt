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

class RemoveNodeCommandTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `prints the cancellation behavior, progress and success on stdout`() {
        withAdmin({ _, report ->
            report("ranges that still have to give up old or complete their copies: 4")
            report("ranges that still have to give up old or complete their copies: 2")
            CompletableFuture.completedFuture(Unit)
        }) { address ->
            val result = runCommand(address.text, "old")

            assertEquals(0, result.code)
            assertEquals(
                listOf(
                    "Removing old. Once accepted, the removal continues if this command stops early.",
                    "ranges that still have to give up old or complete their copies: 4",
                    "ranges that still have to give up old or complete their copies: 2",
                    "Removal complete.",
                ),
                result.stdout,
            )
            assertEquals(emptyList(), result.stderr)
        }
    }

    @Test
    fun `prints one error line and exits with one after a removal failure`() {
        withAdmin({ _, report ->
            report("ranges that still have to give up old or complete their copies: 4")
            CompletableFuture.failedFuture(IllegalStateException("the node\nis closing"))
        }) { address ->
            val result = runCommand(address.text, "old")

            assertEquals(1, result.code)
            assertEquals(
                listOf("Removing old. Once accepted, the removal continues if this command stops early.", "ranges that still have to give up old or complete their copies: 4"),
                result.stdout,
            )
            assertEquals(listOf("Removal not confirmed: the node is closing. It goes on if the cluster has accepted it. Run the same command again to find out."), result.stderr)
        }
    }

    @Test
    fun `a refusal says that nothing goes on`() {
        withAdmin({ _, _ -> CompletableFuture.failedFuture(IllegalArgumentException("node old is unknown to the cluster")) }) { address ->
            val result = runCommand(address.text, "old")

            assertEquals(1, result.code)
            assertEquals(listOf("Removal refused: node old is unknown to the cluster"), result.stderr)
        }
    }

    @Test
    fun `prints usage and exits with two for a wrong number of arguments or an invalid one`() {
        for (args in listOf(
            arrayOf("localhost:9000"),
            arrayOf("localhost:9000", "old", "localhost:9001"),
            arrayOf("localhost", "old"),
            arrayOf("localhost:99999", "old"),
            arrayOf("localhost:9000", ""),
        )) {
            val result = runCommand(*args)

            assertEquals(2, result.code)
            assertEquals(emptyList(), result.stdout)
            assertContains(result.stderr, "Usage: server remove-node <admin host:port> <id>")
        }
    }

    @Test
    fun `the command exits when the admin connection goes silent`() {
        val admin = launchAdmin()
        try {
            val port = admin.awaitLine("admin ready on ").substringAfterLast(' ')
            val command = launchServerProgram(
                name = "remove-node",
                directory = directory,
                arguments = listOf("remove-node", "127.0.0.1:$port", "old"),
            )
            try {
                command.awaitLine("waiting for the leaders of the ranges to confirm that old has none")
                admin.freeze()

                assertTrue(command.process.waitFor(40, TimeUnit.SECONDS), "command did not exit:\n${command.text()}")
                assertEquals(1, command.process.exitValue(), command.text())
                val lines = command.text().trimEnd().lines()
                assertEquals(3, lines.size, command.text())
                assertContains(lines.last(), "Run the same command again")
            } finally {
                command.kill()
            }
        } finally {
            admin.kill()
        }
    }

    @Test
    fun `the command exits when something else listens at the admin address`() = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { silent ->
        val result = runCommand("127.0.0.1:${silent.localPort}", "old")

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
        val code = runRemoveNode(args.asList(), PrintStream(stdout, true, Charsets.UTF_8), PrintStream(stderr, true, Charsets.UTF_8))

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
            val server = serveAdmin(InetSocketAddress("127.0.0.1", 0)) { _, report ->
                report("waiting for the leaders of the ranges to confirm that old has none")
                CompletableFuture<Unit>()
            }
            println("admin ready on ${server.port}")

            server.awaitTermination()
        }
    }
}
