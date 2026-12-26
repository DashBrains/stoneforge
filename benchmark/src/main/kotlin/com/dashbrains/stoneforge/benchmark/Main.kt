package com.dashbrains.stoneforge.benchmark

import com.dashbrains.stoneforge.client.RemoteStore
import java.util.Locale
import kotlin.system.exitProcess

/** Measures a running cluster and prints one table row for each workload and number of clients. */
fun main(args: Array<String>) {
    val options = try {
        BenchmarkOptions.parse(args.toList())
    } catch (invalid: IllegalArgumentException) {
        System.err.println(invalid.message)
        exitProcess(2)
    }

    val stores = List(options.connections) { RemoteStore(options.serverFor(it)) }
    try {
        run(options, stores)
    } finally {
        stores.forEach(RemoteStore::close)
    }
}

private fun run(options: BenchmarkOptions, stores: List<RemoteStore>) {
    val load = Load(stores, options.data, options.warmup, options.duration)
    if (options.fill) load.fill()

    println("| Workload | Clients | Calls/s | p50 ms | p99 ms | p99.9 ms | Max ms | Failed |")
    println("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")

    for (workload in options.workloads) {
        for (clients in options.clients) println(row(workload, clients, load.run(workload, clients)))
    }
}

private fun row(workload: Workload, clients: Int, result: LoadResult): String {
    val latencies = listOf(0.5, 0.99, 0.999, 1.0).joinToString(" | ") { "%.2f".format(Locale.ROOT, result.latencyMillis(it)) }

    return "| ${workload.label} | $clients | ${"%,.0f".format(Locale.ROOT, result.callsPerSecond)} | $latencies | ${result.failed} |"
}
