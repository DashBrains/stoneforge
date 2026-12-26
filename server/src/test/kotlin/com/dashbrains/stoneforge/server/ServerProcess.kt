package com.dashbrains.stoneforge.server

import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.appendText
import kotlin.io.path.createFile
import kotlin.io.path.notExists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.fail

/** The settings of one server, which can be launched again after its process ends. */
internal class ServerSettings(
    val nodeId: String,
    private val directory: Path,
    private val members: Map<String, InetSocketAddress>,
    private val clientAddress: InetSocketAddress,
    val dataDirectory: Path = directory.resolve("$nodeId-data"),
    private val snapshotEntryCount: Int = 50_000,
) {
    fun launch(): ServerProcess {
        val config = directory.resolve("$nodeId.properties")
        config.writeText("node.id=$nodeId\ndata.dir=$dataDirectory\n")
        config.appendText("client.address=${clientAddress.text}\nsnapshot.entries=$snapshotEntryCount\n")
        members.forEach { (id, address) -> config.appendText("member.$id=${address.text}\n") }

        val output = directory.resolve("$nodeId.log").apply { if (notExists()) createFile() }
        val process = ProcessBuilder(
            File(System.getProperty("stoneforge.test.javaHome"), "bin/java").path,
            "-Xmx512m", "-cp", System.getProperty("stoneforge.test.mainClasspath"),
            "com.dashbrains.stoneforge.server.MainKt", config.toString(),
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(output.toFile())).start()

        // A test JVM that is stopped early does not run its cleanup, and the server would outlive it.
        Runtime.getRuntime().addShutdownHook(Thread { process.destroyForcibly() })

        return ServerProcess(process, output)
    }

    private val InetSocketAddress.text: String get() = "$hostString:$port"
}

internal class ServerProcess(val process: Process, private val output: Path) {

    fun awaitLine(text: String): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            output.readText().lines().firstOrNull { text in it }?.let { return it }
            Thread.sleep(20)
        }

        fail("no line containing '$text' in:\n${output.readText()}")
    }

    fun text(): String = output.readText()

    /** Ends the process with SIGKILL, so it cannot finish anything. */
    fun kill() {
        process.destroyForcibly().waitFor()
    }

    /** Freezes the process with SIGSTOP. It keeps its state and does not know that time passes. */
    fun freeze() = signal("STOP")

    fun resume() = signal("CONT")

    private fun signal(name: String) {
        ProcessBuilder("kill", "-$name", process.pid().toString()).start().waitFor()
    }
}
