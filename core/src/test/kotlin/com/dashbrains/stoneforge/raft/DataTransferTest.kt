package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.StatePart
import io.microraft.model.message.InstallSnapshotRequest
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.WriteBatch
import java.nio.file.Path
import java.util.Random
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

class DataTransferTest {

    @TempDir
    lateinit var directory: Path

    private val loop = EventLoop()
    private var term = 1
    private val members = GroupMembers.first(setOf("n1", "n4"), voting = setOf("n1"))
    private val sent = mutableListOf<ReplicaMessage>()
    private val targets = mutableListOf<String>()
    private val passedOn = mutableListOf<InstallSnapshotRequest>()
    private val installed = mutableListOf<FirstData>()
    private val database by lazy { NodeDatabase.open(directory) }
    private val state by lazy {
        NodeIdentity("n1", setOf("n1", "n2", "n3"), splitKeys = emptyList()).claim(database)
        AppliedState(database, KeyRange.ALL)
    }
    private val sender by lazy { DataSender(state, maxPartBytes = 1, Random(2), ::send, ::runAfterSeconds) }
    private val receiver by lazy { receiver(state, database) }

    @AfterTest
    fun close() = database.close()

    @Test
    fun `the sender never continues a transfer from newer data`() {
        put(1, "a", "b")
        sender.onRequest("n2", request(1, Bytes.EMPTY))
        put(2, "c")
        sender.onRequest("n2", request(1, Bytes.EMPTY))
        assertEquals(listOf(1L, 1L), sent.map { (it as ReplicaMessage.Data).part.appliedIndex }, "a repeated request changed the data")

        sender.onRequest("n2", request(2, Bytes.EMPTY))
        sender.onRequest("n2", request(1, bytes("b")))
        sender.onRequest("n2", request(2, bytes("b")))

        assertEquals(ReplicaMessage.DataExpired(1), sent[3])
        assertEquals(2, assertIs<ReplicaMessage.Data>(sent[4]).part.appliedIndex)
    }

    @Test
    fun `the sender forgets an idle transfer but not an active one`() {
        put(1, "a", "b")
        sender.onRequest("n2", request(1, Bytes.EMPTY))
        repeat(5) {
            loop.runFor(8_000)
            sender.onRequest("n2", request(1, bytes("b")))
        }
        assertIs<ReplicaMessage.Data>(sent.last())

        assertEquals(1, database.rocks.getLongProperty("rocksdb.num-snapshots"))

        loop.runFor(30_000)
        assertEquals(0, database.rocks.getLongProperty("rocksdb.num-snapshots"))
        sender.onRequest("n2", request(1, bytes("b")))
        assertEquals(ReplicaMessage.DataExpired(1), sent.last())
    }

    @Test
    fun `the receiver takes each part once, in order and from one transfer`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        val id = lastRequest().transferId
        val first = data(id, 7, start = "", "a", next = "b")

        receiver.onData("n3", first)
        receiver.onData("n1", data(id + 1, 9, start = "", "a", next = null))
        assertEquals(1, sent.size)

        receiver.onData("n1", first)
        receiver.onData("n1", first)
        assertEquals(request(id, bytes("b")), sent.last())
        assertEquals(2, sent.size)

        receiver.onData("n1", data(id, 7, start = "b", "b", next = null))
        val received = assertIs<SnapshotContent.ReceivedData>(passedOn.single().snapshotChunk?.operation)
        assertEquals(7, received.appliedIndex)
        assertEquals(listOf(received.fileName), database.receivedDirectory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `the receiver repeats a lost request, then gives up and accepts a new offer`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        loop.runFor(3_000)
        assertEquals(3, sent.size)
        assertEquals(1, sent.toSet().size)

        loop.runFor(20_000)
        val count = sent.size
        loop.runFor(20_000)
        assertEquals(count, sent.size, "the receiver kept asking")

        receiver.onOffer(offer(snapshotIndex = 5))
        assertEquals(count + 1, sent.size)
    }

    @Test
    fun `the receiver fetches again when the data is older than the latest offer`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        val first = lastRequest()
        receiver.onOffer(offer(snapshotIndex = 10))

        receiver.onData("n1", data(first.transferId, 7, start = "", "a", next = null))
        assertEquals(emptyList(), passedOn)
        val second = lastRequest()
        assertNotEquals(first.transferId, second.transferId)

        receiver.onData("n1", data(second.transferId, 12, start = "", "a", next = null))
        assertEquals(10, passedOn.single().snapshotIndex)
        assertEquals(12, assertIs<SnapshotContent.ReceivedData>(passedOn.single().snapshotChunk?.operation).appliedIndex)
    }

    @Test
    fun `a late message from a finished transfer does not touch the file handed over`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        val last = data(lastRequest().transferId, 7, start = "", "a", next = null)
        receiver.onData("n1", last)
        val handedOver = database.receivedDirectory.listDirectoryEntries().single()
        val size = handedOver.fileSize()

        receiver.onOffer(offer(snapshotIndex = 10))
        receiver.onData("n1", last)

        assertEquals(size, handedOver.fileSize())
    }

    @Test
    fun `the receiver never mixes parts of different views`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        val id = lastRequest().transferId
        receiver.onData("n1", data(id, 7, start = "", "a", next = "b"))

        receiver.onData("n1", data(id, 7, start = "b", "b", next = null, viewId = 2))

        assertEquals(emptyList(), passedOn)
        assertEquals(emptyList(), database.receivedDirectory.listDirectoryEntries())
    }

    @Test
    fun `the receiver refuses data with a key of another range`() {
        val ownRange = AppliedState(database, KeyRange(id = 1, Bytes.EMPTY, end = bytes("b")))
        val receiver = receiver(ownRange, database)
        receiver.onOffer(offer(snapshotIndex = 5))

        receiver.onData("n1", data(lastRequest().transferId, 7, start = "", "b", next = null))

        assertEquals(emptyList(), passedOn)
        assertEquals(emptyList(), database.receivedDirectory.listDirectoryEntries())
    }

    /** Both sides start with one range, and the sender has cut it twice. */
    @Test
    fun `a transfer goes on with the ranges that the sender has cut off`() = NodeDatabase.open(directory.resolve("behind")).use { behind ->
        val receiver = receiver(AppliedState(behind, KeyRange.ALL), behind)
        put(1, "a", "b", "z")
        state.split(2, bytes("m"), newRangeId = 7, ::addFirstMembers)
        state.split(3, bytes("b"), newRangeId = 8, ::addFirstMembers)
        receiver.onOffer(offer(snapshotIndex = 3))

        val received = transferTo(receiver)
        assertEquals(3, received.appliedIndex)
        assertEquals(listOf(8L to bytes("b"), 7L to bytes("m")), received.following.map { it.id to it.start })
        assertEquals(listOf(1L, 1L), received.following.map { it.appliedIndex })
        assertEquals(listOf(members, members), received.following.map { it.firstMembers })
        assertEquals(received.fileNames.toSet(), behind.receivedDirectory.listDirectoryEntries().map { it.name }.toSet())
    }

    /** An earlier version did not store who first kept a range, because that never changed. */
    @Test
    fun `a transfer brings a range that was split before nodes could be replaced`() = NodeDatabase.open(directory.resolve("behind")).use { behind ->
        val receiver = receiver(AppliedState(behind, KeyRange.ALL), behind)
        put(1, "a", "z")
        state.split(2, bytes("m"), newRangeId = 7) { _, _ -> }
        receiver.onOffer(offer(snapshotIndex = 2))

        val upper = transferTo(receiver).following.single()

        assertEquals(7L to null, upper.id to upper.firstMembers)
    }

    /** The report that made the node open the range can be older than a split. The upper range comes with its own report. */
    @Test
    fun `a new member gets only the first range that the leader has left, with its end`() = withNewMember(KeyRange.ALL) { _, receiver, files ->
        put(1, "a", "m", "z")
        state.split(2, bytes("m"), newRangeId = 7, ::addFirstMembers)

        receiver.fetchFirst("n1")
        receiver.fetchFirst("n1")
        assertEquals(1, sent.size, "each message of the leader starts another transfer")
        answerUntil(receiver) { installed.isNotEmpty() }

        assertEquals(FirstData(2, files().single(), end = bytes("m")), installed.single())
        assertEquals(emptyList(), passedOn)
    }

    /** The upper keys belong to another range by now, which can be on this node already. */
    @Test
    fun `a new member refuses data that reaches behind the range it opened`() = withNewMember(KeyRange(1, Bytes.EMPTY, end = bytes("m"))) { _, receiver, files ->
        receiver.fetchFirst("n1")
        val part = StatePart(1, 7, listOf(Entry(bytes("a"), Bytes.EMPTY)), nextKey = null, viewEnd = null)
        receiver.onData("n1", ReplicaMessage.Data(lastRequest().transferId, viewId = 1, Bytes.EMPTY, part))

        assertEquals(emptyList(), installed)
        assertEquals(emptyList(), files())
    }

    /** Two members that joined can both be empty. The mark of applied entries would never say that anything is missing. */
    @Test
    fun `a new member takes nothing from a node that has no data itself`() = withNewMember(KeyRange.ALL) { _, receiver, files ->
        receiver.fetchFirst("n1")
        receiver.onData("n1", ReplicaMessage.Data(lastRequest().transferId, viewId = 1, Bytes.EMPTY, StatePart(1, 0, emptyList(), nextKey = null)))

        assertEquals(emptyList(), installed)
        assertEquals(emptyList(), files())
    }

    private fun withNewMember(range: KeyRange, test: (AppliedState, DataReceiver, files: () -> List<String>) -> Unit) =
        NodeDatabase.open(directory.resolve("new")).use { new ->
            val state = AppliedState(new, range)

            test(state, receiver(state, new)) { new.receivedDirectory.listDirectoryEntries().map { it.name } }
        }

    /** A leader that joined later can lack a range that was cut off, while the others need this node to elect a leader for that. */
    @Test
    fun `the receiver asks another voter after the leader refused or went silent`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        receiver.onExpired("n1", ReplicaMessage.DataExpired(lastRequest().transferId))

        receiver.onOffer(offer(snapshotIndex = 5))
        assertEquals("n3", targets.last())
        loop.runFor(20_000)

        // Nobody else is left, so it starts with the leader again.
        receiver.onOffer(offer(snapshotIndex = 5))
        assertEquals("n1", targets.last())
        receiver.onExpired("n1", ReplicaMessage.DataExpired(lastRequest().transferId))
        receiver.onOffer(offer(snapshotIndex = 5))
        receiver.onData("n3", data(lastRequest().transferId, 7, start = "", "a", next = null))
        assertEquals(7, assertIs<SnapshotContent.ReceivedData>(passedOn.single().snapshotChunk?.operation).appliedIndex)

        receiver.onOffer(offer(snapshotIndex = 10))
        assertEquals("n1", targets.last(), "it forgot what the leader could not do after the data had arrived")
    }

    /** Asking the leader again would lead back to the same outdated voter each time. */
    @Test
    fun `the receiver asks the next voter when the data of one is too old`() {
        val offer = snapshotOffer("n1", snapshotIndex = 10, term = 1, membersView(listOf("n1", "n2", "n3", "n4").map { ReplicaId(it, 0) }))
        receiver.onOffer(offer)
        receiver.onExpired("n1", ReplicaMessage.DataExpired(lastRequest().transferId))
        receiver.onOffer(offer)
        assertEquals("n3", targets.last())

        receiver.onData("n3", data(lastRequest().transferId, 9, start = "", "a", next = null))

        assertEquals("n4", targets.last())
        receiver.onData("n4", data(lastRequest().transferId, 10, start = "", "a", next = null))
        assertEquals(10, assertIs<SnapshotContent.ReceivedData>(passedOn.single().snapshotChunk?.operation).appliedIndex)
    }

    /** The network delivers the first request again after the sender has lost the transfer and applied a split. */
    @Test
    fun `the receiver never mixes data from before and after a split`() = NodeDatabase.open(directory.resolve("behind")).use { behind ->
        val receiver = receiver(AppliedState(behind, KeyRange.ALL), behind)
        put(1, "a", "z")
        receiver.onOffer(offer(snapshotIndex = 1))
        val firstRequest = lastRequest()
        sender.onRequest("n2", firstRequest)
        receiver.onData("n1", assertIs<ReplicaMessage.Data>(sent.last()))
        val secondRequest = lastRequest()
        assertEquals(bytes("z"), secondRequest.start)

        sender.close()
        state.split(2, bytes("m"), newRangeId = 7, ::addFirstMembers)
        sender.onRequest("n2", firstRequest)
        sender.onRequest("n2", secondRequest)
        receiver.onData("n1", assertIs<ReplicaMessage.Data>(sent.last()))

        assertEquals(emptyList(), passedOn)
        assertEquals(emptyList(), behind.receivedDirectory.listDirectoryEntries())
    }

    @Test
    fun `the receiver drops a transfer that it no longer needs`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        val id = lastRequest().transferId
        receiver.onData("n1", data(id, 7, start = "", "a", next = "b"))

        put(5, "a")
        receiver.onData("n1", data(id, 7, start = "b", "b", next = null))

        assertEquals(emptyList(), passedOn)
        assertEquals(emptyList(), database.receivedDirectory.listDirectoryEntries())
    }

    /** The other node has applied a split that this one has not reached. */
    @Test
    fun `the sender refuses a request for a range that it has not cut yet`() {
        put(1, "a", "z")

        sender.onRequest("n2", ReplicaMessage.DataRequest(1, Bytes.EMPTY, end = bytes("m")))

        assertEquals(listOf<ReplicaMessage>(ReplicaMessage.DataExpired(1)), sent)
        assertEquals(0, database.rocks.getLongProperty("rocksdb.num-snapshots"))
    }

    @Test
    fun `the receiver starts over when it cannot store the data`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        val id = lastRequest().transferId
        // The file can be written, but syncing its directory fails.
        database.receivedDirectory.toFile().setReadable(false)
        try {
            receiver.onData("n1", data(id, 7, start = "", "a", next = null))
        } finally {
            database.receivedDirectory.toFile().setReadable(true)
        }

        assertEquals(emptyList(), database.receivedDirectory.listDirectoryEntries())
        receiver.onOffer(offer(snapshotIndex = 5))

        assertEquals(emptyList(), passedOn)
        assertNotEquals(id, lastRequest().transferId)
    }

    @Test
    fun `the receiver drops every file of a transfer even if one of them cannot be deleted`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        val id = lastRequest().transferId
        receiver.onData("n1", data(id, 7, start = "", "a", next = "m"))
        val first = database.receivedDirectory.listDirectoryEntries().single()
        receiver.onData("n1", data(id, 1, start = "m", "m", next = "z", rangeId = 7))
        assertEquals(2, database.receivedDirectory.listDirectoryEntries().size)
        // A directory that is not empty cannot be deleted like a file.
        first.deleteExisting()
        first.resolve("inside").createDirectories()

        receiver.onExpired("n1", ReplicaMessage.DataExpired(id))

        assertEquals(listOf(first), database.receivedDirectory.listDirectoryEntries())
    }

    @Test
    fun `closing drops what both sides hold`() {
        put(1, "a", "b")
        sender.onRequest("n2", request(1, Bytes.EMPTY))
        receiver.onOffer(offer(snapshotIndex = 5))
        val id = lastRequest().transferId
        receiver.onData("n1", data(id, 7, start = "", "a", next = "b"))

        sender.close()
        receiver.close()

        assertEquals(emptyList(), database.receivedDirectory.listDirectoryEntries())
        sender.onRequest("n2", request(1, bytes("b")))
        assertEquals(ReplicaMessage.DataExpired(1), sent.last())
    }

    @Test
    fun `the receiver keeps the newest offer of a leader`() {
        receiver.onOffer(offer(snapshotIndex = 5))
        val id = lastRequest().transferId

        receiver.onOffer(offer(snapshotIndex = 4))
        receiver.onData("n1", data(id, 7, start = "", "a", next = null))

        assertEquals(5, passedOn.single().snapshotIndex)
    }

    @Test
    fun `the receiver leaves an old leader's offer to MicroRaft and follows a new leader`() {
        term = 2
        receiver.onOffer(offer(snapshotIndex = 5, term = 2))
        val first = lastRequest()

        receiver.onOffer(offer(snapshotIndex = 4, term = 1))
        assertEquals(1, passedOn.single().term, "MicroRaft has to reject the offer of an old leader")
        receiver.onOffer(offer(snapshotIndex = 5, term = 3, sender = "n3"))

        assertEquals(listOf("n1", "n3"), targets)
        assertNotEquals(first.transferId, lastRequest().transferId)
    }

    @Test
    fun `the receiver fetches nothing when its own data reaches the snapshot`() {
        put(5, "a")

        receiver.onOffer(offer(snapshotIndex = 5))

        assertEquals(emptyList(), sent)
        assertEquals(SnapshotContent.AppliedData, passedOn.single().snapshotChunk?.operation)
    }

    private fun receiver(state: AppliedState, database: NodeDatabase) =
        DataReceiver("n2", state, database.receivedDirectory, Random(1), { term }, ::send, ::runAfterSeconds, passedOn::add, installed::add)

    private fun send(target: String, message: ReplicaMessage) {
        targets += target
        sent += message
    }

    /** Lets the sender answer the last request, and the receiver ask for the next part until it has them all. */
    private fun transferTo(receiver: DataReceiver): SnapshotContent.ReceivedData {
        answerUntil(receiver) { passedOn.isNotEmpty() }

        return assertIs<SnapshotContent.ReceivedData>(passedOn.single().snapshotChunk?.operation)
    }

    private fun answerUntil(receiver: DataReceiver, isDone: () -> Boolean) {
        while (!isDone()) {
            check(sent.size < 20) { "the transfer does not end" }
            sender.onRequest("n2", lastRequest())
            receiver.onData("n1", assertIs<ReplicaMessage.Data>(sent.last()))
        }
    }

    /** What the state machine stores for a new range. */
    private fun addFirstMembers(batch: WriteBatch, range: KeyRange) = GroupMembers.putFirst(batch, database, range, members)

    private fun lastRequest() = sent.last() as ReplicaMessage.DataRequest

    private fun runAfterSeconds(seconds: Long, task: () -> Unit) = loop.after(seconds * 1_000, task)

    private fun put(index: Long, vararg keys: String) {
        state.apply(index, Write(keys.map { Mutation.Put(bytes(it), bytes("value")) }))
    }

    private fun data(id: Long, index: Long, start: String, key: String, next: String?, rangeId: Long = 1, viewId: Long = 1) =
        ReplicaMessage.Data(id, viewId, bytes(start), StatePart(rangeId, index, listOf(Entry(bytes(key), bytes("value"))), next?.let(::bytes)))

    private fun request(id: Long, start: Bytes) = ReplicaMessage.DataRequest(id, start, end = null)

    private fun bytes(text: String) = Bytes.ofUtf8(text)

    private fun offer(snapshotIndex: Long, term: Int = 1, sender: String = "n1") = snapshotOffer(sender, snapshotIndex, term)
}
