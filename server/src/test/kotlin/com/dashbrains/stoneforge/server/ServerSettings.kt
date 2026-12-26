package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.cluster.NodeProcess
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.HexFormat
import kotlin.io.path.appendText
import kotlin.io.path.writeText

/** The settings of one server, which can be launched again after its process ends. */
internal class ServerSettings(
    val nodeId: String,
    private val directory: Path,
    private val members: Map<String, InetSocketAddress>,
    private val clientAddress: InetSocketAddress,
    val dataDirectory: Path = directory.resolve("$nodeId-data"),
    private val snapshotEntryCount: Int = 50_000,
    private val splitKeys: List<Bytes> = emptyList(),
) {
    fun launch(): NodeProcess {
        val config = directory.resolve("$nodeId.properties")
        config.writeText("node.id=$nodeId\ndata.dir=$dataDirectory\n")
        config.appendText("client.address=${clientAddress.text}\nsnapshot.entries=$snapshotEntryCount\n")
        if (splitKeys.isNotEmpty()) config.appendText("split.keys=${splitKeys.joinToString(",") { "0x" + HexFormat.of().formatHex(it.toByteArray()) }}\n")
        members.forEach { (id, address) -> config.appendText("member.$id=${address.text}\n") }

        return NodeProcess.launch(
            name = nodeId,
            javaHome = System.getProperty("stoneforge.test.javaHome"),
            classpath = System.getProperty("stoneforge.test.mainClasspath"),
            mainClass = "com.dashbrains.stoneforge.server.MainKt",
            arguments = listOf(config.toString()),
            directory = directory,
        )
    }

    private val InetSocketAddress.text: String get() = "$hostString:$port"
}
