package com.dashbrains.stoneforge.simulation

/** Crashes random nodes, at times all of them, and splits the network, until told to stop. */
internal class SimulatedFaults(private val cluster: SimulatedCluster) {

    private val loop = cluster.loop
    private val random = cluster.random
    private var active = true

    var crashCount = 0
        private set

    init {
        scheduleNext()
    }

    fun stopAndRepair() {
        active = false
        cluster.heal()
        cluster.nodeIds.filter { cluster.node(it) == null }.forEach(cluster::start)
    }

    private fun scheduleNext() {
        loop.after(500 + random.nextLong(5_000)) {
            if (active) {
                injectOne()
                scheduleNext()
            }
        }
    }

    private fun injectOne() {
        val target = cluster.nodeIds[random.nextInt(cluster.nodeIds.size)]

        when (random.nextInt(8)) {
            0, 1, 2, 3 -> crashAndRestart(target)
            4 -> cluster.nodeIds.forEach(::crashAndRestart)
            5, 6 -> cluster.isolate(randomMinority())
            else -> cluster.heal()
        }
    }

    private fun randomMinority(): Set<String> {
        val largest = ((cluster.nodeIds.size - 1) / 2).coerceAtLeast(1)

        return cluster.nodeIds.shuffled(random).take(1 + random.nextInt(largest)).toSet()
    }

    private fun crashAndRestart(id: String) {
        if (cluster.node(id) == null) return

        cluster.crash(id)
        crashCount++
        loop.after(100 + random.nextLong(4_000)) { if (active && cluster.node(id) == null) cluster.start(id) }
    }
}
