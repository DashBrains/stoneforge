package com.dashbrains.stoneforge.benchmark

import java.net.InetSocketAddress
import java.time.Duration

private val DEFAULTS = mapOf(
    "servers" to "127.0.0.1:7101,127.0.0.1:7102,127.0.0.1:7103",
    "workloads" to Workload.entries.joinToString(",") { it.label },
    "clients" to "1,100,1000",
    "connections" to "12",
    "keys" to "100000",
    "value.bytes" to "256",
    "batch" to "100",
    "scan.limit" to "100",
    "warmup.seconds" to "3",
    "seconds" to "10",
    "fill" to "true",
)

/** Settings given as `name=value`. */
internal class BenchmarkOptions private constructor(private val values: Map<String, String>) {

    private val servers = list("servers").associateWith { address ->
        val port = requireNotNull(address.substringAfterLast(':', "").toIntOrNull()) { "servers needs host:port, got '$address'" }
        InetSocketAddress.createUnresolved(address.substringBeforeLast(':'), port)
    }
    val workloads = list("workloads").map { label ->
        requireNotNull(Workload.entries.find { it.label == label }) { "unknown workload '$label', use one of ${Workload.entries.map { it.label }}" }
    }
    val clients = list("clients").map { positive("clients", it) }
    val connections = positive("connections")
    val data = DataShape(positive("keys"), positive("value.bytes"), positive("batch"), positive("scan.limit"))
    val warmup: Duration = Duration.ofSeconds(positive("warmup.seconds").toLong())
    val duration: Duration = Duration.ofSeconds(positive("seconds").toLong())
    val fill = values.getValue("fill").toBooleanStrict()

    /** Connection [index] uses only one server. Otherwise it could move to another one and leave the load uneven. */
    fun serverFor(index: Int): Map<String, InetSocketAddress> {
        val (id, address) = servers.toList()[index % servers.size]

        return mapOf(id to address)
    }

    private fun list(name: String): List<String> = values.getValue(name).split(',').map(String::trim)

    private fun positive(name: String, value: String = values.getValue(name)): Int =
        requireNotNull(value.toIntOrNull()?.takeIf { it > 0 }) { "$name needs whole numbers above zero, got '$value'" }

    companion object {
        fun parse(arguments: List<String>): BenchmarkOptions {
            val given = arguments.associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val unknown = given.keys - DEFAULTS.keys
            require(unknown.isEmpty()) { "unknown options $unknown, use name=value with ${DEFAULTS.keys}" }

            return BenchmarkOptions(DEFAULTS + given)
        }
    }
}
