package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.PeerDirectory
import com.dashbrains.stoneforge.network.PeerMessageCodec
import com.dashbrains.stoneforge.network.PeerService
import com.dashbrains.stoneforge.network.deliverToPeer
import com.dashbrains.stoneforge.network.describeCluster
import com.dashbrains.stoneforge.network.localAddresses
import com.dashbrains.stoneforge.network.proto.DescribeRequest
import com.dashbrains.stoneforge.network.proto.DescribeResponse
import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.range.JoinedMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.KnownPeers
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.RangeList
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import io.grpc.BindableService
import io.grpc.Status
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.grpc.stub.StreamObserver
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class NodeJoiningTest {
    @TempDir
    lateinit var directory: Path

    private val addresses = localAddresses(listOf("n1", "n2", "n3", "later", "new"))
    private val founders = addresses.filterKeys { it in setOf("n1", "n2", "n3") }
    private val splitKeys = listOf(Bytes.ofUtf8("m"))
    private val splitKeysHash = KeyRange.fingerprint(splitKeys)

    @Test
    fun `a running founder describes the cluster to a new node`() {
        val n1 = NodeOptions("n1", founders, directory.resolve("n1"), splitKeys = splitKeys)
        val joining = joining("new", addresses.getValue("new"), addresses.getValue("n1"), directory.resolve("new"))

        StoneforgeNode.start(n1).use {
            NodeDatabase.open(joining.dataDirectory).use { database ->
                val identity = joining.claimIdentity(database)

                assertFalse(identity.isFounder)
                assertEquals(founders.keys, identity.members)
                assertEquals(founders.mapValues { it.value.port }, identity.contacts.mapValues { it.value?.port })
                assertEquals(splitKeys, identity.splitKeys)
                assertEquals(KeyRange.cutAt(splitKeys), RangeList.read(database).map { it.range })
            }
        }
    }

    @Test
    fun `the joined identity survives power loss and accepts a first message from a later member`() {
        val seed = addresses.getValue("later")
        val own = addresses.getValue("new")
        val options = joining("new", own, seed, directory.resolve("new"))
        val crashed = directory.resolve("crashed")
        val cluster = NodeIdentity("later", founders.keys, splitKeys, instanceId = 19, founderAddresses = founders)
        val current = mapOf("later" to seed, "n1" to addresses.getValue("n1"))
        val stored = withPeerServer(seed, descriptionService(describeCluster(cluster, emptyMap(), current) { id -> 23L.takeIf { id == "n1" } })) {
            NodeDatabase.open(options.dataDirectory).use { database ->
                options.claimIdentity(database).also { database.copyAfterPowerLoss(options.dataDirectory, crashed) }
            }
        }

        val restarted = joining("new", own, seed, crashed)
        val peerCrash = directory.resolve("peer-crash")
        NodeDatabase.open(crashed).use { database ->
            val identity = restarted.claimIdentity(database)
            assertEquals(stored, identity)
            assertEquals(stored, restarted.copy(joinThrough = null).claimIdentity(database), "it needs the setting only once")
            assertEquals(setOf("later", "n1"), identity.contacts.keys)
            assertEquals(founders.keys, identity.members)

            KnownPeers(database).use { knownPeers ->
                val directory = PeerDirectory(identity.members, restarted.members, identity.contacts, { JoinedMembers.NONE }, { emptyMap() }, System::nanoTime)
                val handled = CompletableFuture<String>()
                val service = PeerService(
                    "new", identity.members, directory, knownPeers, splitKeysHash,
                    voters = { emptyMap() }, description = { null }, onStorageFailure = { handled.completeExceptionally(it) },
                ) { sender, _, _, onHandled ->
                    database.copyAfterPowerLoss(crashed, peerCrash)
                    handled.complete(sender)
                    onHandled()
                }
                withPeerServer(own, service) {
                    assertEquals(Refusal.REMOVED, deliverToPeer(own, message("n3", "new", 17)))
                    assertEquals(Refusal.UNKNOWN, deliverToPeer(own, message("unlisted", "new", 21)))
                    assertEquals(Refusal.OTHER_INSTANCE, deliverToPeer(own, message("n1", "new", 31)), "it lost its data before the new node met it")
                    assertNull(knownPeers["n3"])
                    assertNull(knownPeers["unlisted"])
                    assertEquals(Refusal.NONE, deliverToPeer(own, message("later", "new", 19)))
                    assertEquals("later", handled.get(10, TimeUnit.SECONDS))
                    assertEquals(Refusal.OTHER_INSTANCE, deliverToPeer(own, message("later", "new", 41)))
                }
            }
        }

        NodeDatabase.open(peerCrash).use { database ->
            KnownPeers(database).use { knownPeers ->
                assertEquals(19L, knownPeers["later"])
            }
        }
    }

    @Test
    fun `a joining node refuses both a former founder ID and a current nonfounder ID`() {
        val seed = addresses.getValue("n1")
        val cluster = NodeIdentity("n1", founders.keys, splitKeys, founderAddresses = founders)
        val current = mapOf("n1" to seed, "later" to addresses.getValue("later"))
        withPeerServer(seed, descriptionService(describeCluster(cluster, founders, current) { null })) {
            for (id in listOf("n3", "later")) {
                val options = joining(id, addresses.getValue(id), seed, directory.resolve(id))
                val failure = assertFailsWith<IllegalStateException> { StoneforgeNode.start(options).close() }
                assertContains(checkNotNull(failure.message), "already a founder or member")
                NodeDatabase.open(options.dataDirectory).use { database -> assertNull(NodeIdentity.read(database, id)) }
            }
        }
    }

    /** It would otherwise start as a cluster of its own, although its settings say that it joins another one. */
    @Test
    fun `a node that has created a cluster cannot join another one with the same data`() {
        val alone = NodeOptions("new", mapOf("new" to addresses.getValue("new")), directory.resolve("new"))
        NodeDatabase.open(alone.dataDirectory).use(alone::claimIdentity)

        val failure = assertFailsWith<IllegalStateException> { StoneforgeNode.start(alone.copy(joinThrough = addresses.getValue("n1"))).close() }

        assertContains(checkNotNull(failure.message), "already created a cluster")
    }

    @Test
    fun `a joining node reports when its seed does not answer`() {
        val options = joining("new", addresses.getValue("new"), addresses.getValue("n1"), directory.resolve("new"))

        val failure = assertFailsWith<IllegalStateException> { StoneforgeNode.start(options).close() }

        assertContains(checkNotNull(failure.message), "could not get the cluster description")
        NodeDatabase.open(options.dataDirectory).use { database -> assertNull(NodeIdentity.read(database, "new")) }
    }

    @Test
    fun `a joining node retries an unavailable description`() {
        val seed = addresses.getValue("n1")
        val options = joining("new", addresses.getValue("new"), seed, directory.resolve("new"))
        val description = describeCluster(NodeIdentity("n1", founders.keys, splitKeys), founders, founders) { null }
        val attempts = AtomicInteger()
        val service = object : PeerGrpc.PeerImplBase() {
            override fun describe(request: DescribeRequest, responses: StreamObserver<DescribeResponse>) {
                if (attempts.incrementAndGet() < 3) {
                    responses.onError(Status.UNAVAILABLE.asException())
                    return
                }

                responses.onNext(description)
                responses.onCompleted()
            }
        }

        withPeerServer(seed, service) {
            NodeDatabase.open(options.dataDirectory).use { database ->
                assertEquals(founders.keys, options.claimIdentity(database).members)
            }
        }
        assertEquals(3, attempts.get())
    }

    private fun joining(id: String, address: InetSocketAddress, seed: InetSocketAddress, data: Path) =
        NodeOptions(id, mapOf(id to address), data, joinThrough = seed)

    private fun message(sender: String, target: String, instance: Long): PeerEnvelope =
        PeerEnvelope.newBuilder().setFrom(sender).setTo(target).setSplitKeysHash(splitKeysHash).setInstanceId(instance)
            .addMessages(PeerMessageCodec.encode(1, ReplicaMessage.DataExpired(1))).build()

    private fun descriptionService(description: DescribeResponse) = object : PeerGrpc.PeerImplBase() {
        override fun describe(request: DescribeRequest, responses: StreamObserver<DescribeResponse>) {
            responses.onNext(description)
            responses.onCompleted()
        }
    }

    private fun <T> withPeerServer(address: InetSocketAddress, service: BindableService, run: () -> T): T {
        val server = NettyServerBuilder.forAddress(address).addService(service).build().start()

        try {
            return run()
        } finally {
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)
        }
    }
}
