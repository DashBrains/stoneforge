package com.dashbrains.stoneforge.storage

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KnownPeersTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `keeps the first instance of a peer after immediate power loss`() {
        val original = directory.resolve("original")
        val copy = directory.resolve("copy")
        NodeDatabase.open(original).use { database ->
            KnownPeers(database).use { peers ->
                assertNull(peers["n1"])
                assertEquals(19L, peers.remember("n1", 19))
                database.copyAfterPowerLoss(original, copy)
            }
        }

        NodeDatabase.open(copy).use { database ->
            KnownPeers(database).use { peers ->
                assertEquals(19L, peers["n1"])
                assertEquals(19L, peers.remember("n1", 41))
                assertNull(peers["n2"])
            }
        }
    }
}
