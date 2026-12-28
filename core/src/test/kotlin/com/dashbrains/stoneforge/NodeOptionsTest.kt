package com.dashbrains.stoneforge

import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NodeOptionsTest {
    private val options = NodeOptions("n1", mapOf("n1" to InetSocketAddress.createUnresolved("localhost", 7201)), Path.of("data"))

    /** A shorter time would copy the data of a node that only restarts. */
    @Test
    fun `a node cannot count as lost before a minute has passed`() {
        assertEquals(Duration.ofMinutes(30), options.replaceLostNodesAfter)
        options.copy(replaceLostNodesAfter = Duration.ofMinutes(1))

        val failure = assertFailsWith<IllegalArgumentException> { options.copy(replaceLostNodesAfter = Duration.ofSeconds(59)) }
        assertContains(checkNotNull(failure.message), "after one minute at the earliest")
    }
}
