package com.dashbrains.stoneforge.cluster

import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempFile
import kotlin.io.path.readText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** A JVM that runs one node. It writes what it prints to [output]. */
class NodeProcess private constructor(val process: Process, private val output: Path) {

    val launchTime = System.nanoTime()

    fun awaitLine(text: String): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            output.readText().lines().firstOrNull { text in it }?.let { return it }
            Thread.sleep(20)
        }

        fail("no line containing '$text' in:\n${text()}")
    }

    fun text(): String = output.readText()

    /** Ends the process with SIGKILL, so it cannot finish anything. */
    fun kill() {
        process.destroyForcibly().waitFor()
    }

    /**
     * Asks the process to end with SIGTERM and checks that it prints [lastLine]. The exit code alone
     * does not show whether the shutdown hook worked.
     */
    fun stop(lastLine: String) {
        process.destroy()

        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the process did not stop:\n${text()}")
        assertEquals(143, process.exitValue(), "a JVM stopped by SIGTERM exits with 128 + 15:\n${text()}")
        assertContains(text(), lastLine)
    }

    /** Freezes the process with SIGSTOP. It keeps its state and does not know that time passes. */
    fun freeze() = signal("STOP")

    fun resume() = signal("CONT")

    private fun signal(name: String) {
        val result = ProcessBuilder("kill", "-$name", process.pid().toString()).start().waitFor()
        assertEquals(0, result, "could not send SIG$name")
    }

    companion object {
        /** Starts the main function of [mainClass]. Each launch gets its own output file in [directory]. */
        fun launch(name: String, javaHome: String, classpath: String, mainClass: String, arguments: List<String>, directory: Path): NodeProcess {
            val output = createTempFile(directory, "$name-", ".log")
            val libraries = directory.resolve("$name-libraries").createDirectories()
            val command = listOf("$javaHome/bin/java", "-Xmx512m", "--enable-native-access=ALL-UNNAMED", "-Dstoneforge.log.level=INFO", "-cp", classpath, mainClass) + arguments
            val process = ProcessBuilder(command)
                // RocksDB unpacks its library on each start. A killed process would leave it in the system's temp directory.
                .apply { environment()["ROCKSDB_SHAREDLIB_DIR"] = libraries.toString() }
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start()

            // A test JVM that is stopped early does not run its cleanup, and the process would outlive it.
            Runtime.getRuntime().addShutdownHook(Thread { process.destroyForcibly() })

            return NodeProcess(process, output)
        }
    }
}
