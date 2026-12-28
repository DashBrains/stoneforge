package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.deliverToPeer
import com.dashbrains.stoneforge.network.localAddresses
import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class NodeInstanceTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `a wiped node with its former ID stops and the others go on`() {
        val ids = listOf("n1", "n2", "n3")
        val addresses = localAddresses(ids)
        val original = NodeOptions("n1", addresses, directory.resolve("original"))
        val identity = NodeDatabase.open(original.dataDirectory).use(original::claimIdentity)

        StoneforgeNode.start(NodeOptions("n2", addresses, directory.resolve("n2"))).use { n2 ->
            StoneforgeNode.start(NodeOptions("n3", addresses, directory.resolve("n3"))).use { n3 ->
                StoneforgeNode.start(original).use {
                    for (peer in ids.drop(1)) {
                        val probe = PeerEnvelope.newBuilder().setFrom("n1").setTo(peer).setInstanceId(identity.instanceId)
                            .setSplitKeysHash(KeyRange.fingerprint(emptyList())).build()
                        assertEquals(Refusal.NONE, deliverToPeer(addresses.getValue(peer), probe))
                    }
                    awaitRegistration(n2, n3)
                }

                StoneforgeNode.start(original.copy(dataDirectory = directory.resolve("empty"))).use { wiped ->
                    wiped.stopped.get(10, TimeUnit.SECONDS)
                    assertFalse(n2.stopped.isDone)
                    assertFalse(n3.stopped.isDone)
                    assertEquals(WriteResult.Applied, n2.put(Bytes.ofUtf8("key"), Bytes.EMPTY).get(10, TimeUnit.SECONDS))
                }
            }
        }
    }

    /** Without a record, the others refuse the empty node, but nothing proves to it that it has lost its data. */
    private fun awaitRegistration(vararg nodes: StoneforgeNode) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (nodes.any { it.nodes.current["n1"] == null }) {
            check(System.nanoTime() < deadline) { "n1 was not registered within 20 seconds" }
            Thread.sleep(20)
        }
    }
}
