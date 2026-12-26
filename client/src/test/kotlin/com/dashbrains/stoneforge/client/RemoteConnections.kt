package com.dashbrains.stoneforge.client

import java.util.concurrent.TimeUnit

/** A store passes over a server while it still connects to it. */
internal fun RemoteStore.awaitConnections(nodeIds: Collection<String> = connections.keys) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

    while (nodeIds.any { connections.getValue(it).openStub() == null }) {
        check(System.nanoTime() < deadline) { "the store did not connect to every server" }
        Thread.sleep(10)
    }
}
