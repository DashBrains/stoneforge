package com.dashbrains.stoneforge.clientapi.local

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalEngineTest {

    @Test
    fun `starts in-process, locks the data directory exclusively, and reports no quorum guarantee`() {
        val dataDir = Files.createTempDirectory("stoneforge-local-engine-test").resolve("data")
        val engine = LocalEngine.start(LocalEngineConfig(nodeId = "local-a", dataDir = dataDir))
        try {
            assertTrue(Files.exists(dataDir.resolve("LOCK")), "expected an exclusive lock file in the data directory")
            assertEquals(EngineState.RUNNING, engine.state)

            val availability = engine.availability()
            assertFalse(availability.quorumFaultTolerant, "local embedded profile must not claim quorum fault tolerance")

            assertFailsWith<IllegalStateException> {
                LocalEngine.start(LocalEngineConfig(nodeId = "local-b", dataDir = dataDir))
            }
        } finally {
            engine.close()
        }
    }

    @Test
    fun `close drains and releases the lock, reporting a clean shutdown, and is idempotent`() {
        val dataDir = Files.createTempDirectory("stoneforge-local-engine-test").resolve("data")
        val engine = LocalEngine.start(LocalEngineConfig(nodeId = "local-a", dataDir = dataDir))

        val result = engine.close()
        assertTrue(result.cleanShutdown)
        assertEquals(EngineState.CLOSED, engine.state)

        // Releasing the lock must free the directory for a fresh engine instance.
        val reopened = LocalEngine.start(LocalEngineConfig(nodeId = "local-a", dataDir = dataDir))
        try {
            assertEquals(EngineState.RUNNING, reopened.state)
        } finally {
            reopened.close()
        }

        val secondClose = engine.close()
        assertTrue(secondClose.cleanShutdown)
        assertEquals("already closed", secondClose.detail)
    }
}
