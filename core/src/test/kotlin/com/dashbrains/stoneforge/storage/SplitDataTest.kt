package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.Write
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.WriteBatch
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyToRecursively
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Cuts ranges in one database, and replaces a range with the data of a node that has cut it. */
class SplitDataTest {

    @TempDir
    lateinit var directory: Path

    private val original by lazy { directory.resolve("original") }
    private val database by lazy { NodeDatabase.open(original) }
    private val added = mutableListOf<KeyRange>()
    private val state by lazy {
        NodeIdentity("n1", setOf("n1"), splitKeys = emptyList()).claim(database)
        AppliedState(database, KeyRange.ALL, added::addAll).apply { put(1, "a", "g", "m", "z") }
    }
    private val upper = KeyRange(77, bytes("m"), end = null)
    private val members = GroupMembers.first(setOf("n1"), voting = setOf("n1"))

    @AfterTest
    fun close() = database.close()

    @Test
    fun `a split moves the keys from its key on to the new range`() {
        state.split(2)

        assertEquals(listOf(upper), added)
        assertEquals(listOf(KeyRange.ALL.copy(end = bytes("m")), upper), rangesIn(database))
        val newState = AppliedState(database, upper)
        assertEquals(listOf(listOf("a", "g"), listOf("m", "z")), listOf(state, newState).map(::keysOf))
        assertEquals(listOf(2L, FIRST_SPLIT_INDEX), listOf(state, newState).map { it.appliedIndex })
        assertFailsWith<OutsideRangeException> { state.get(bytes("m")) }
        assertEquals(bytes("m"), state.scan(Scan(bytes("a"), end = null, limit = 10)).nextKey)
    }

    @Test
    fun `refuses to cut a range where it starts or outside of it`() {
        state.split(2)

        for (key in listOf("", "m", "z")) assertFailsWith<IllegalStateException> { state.split(3, key, newRangeId = 78) }

        assertEquals(2, state.appliedIndex)
        assertEquals(2, rangesIn(database).size)
    }

    /** Cuts the log of the database after every few bytes of the split, as a crash in the middle of a sync can. */
    @OptIn(ExperimentalPathApi::class)
    @Test
    fun `a crash keeps all of a split or nothing of it`() {
        state
        database.sync()
        val before = logOf(original).fileSize()
        state.split(2) { batch, range -> batch.put(database.metadata, range.storageKey(MARKER), byteArrayOf(1)) }
        database.sync()
        val after = logOf(original).fileSize()
        val copy = directory.resolve("copy")
        database.copyAfterPowerLoss(original, copy)

        val seen = (before..after step 5).plus(after).map { length ->
            val torn = directory.resolve("torn$length")
            copy.copyToRecursively(torn, followLinks = false, overwrite = false)
            FileChannel.open(logOf(torn), StandardOpenOption.WRITE).use { it.truncate(length) }

            NodeDatabase.open(torn).use(::describe)
        }

        val untouched = listOf("1 up to entry 1, first Raft state: false")
        val split = listOf("1 up to entry 2, first Raft state: false", "77 up to entry 1, first Raft state: true")
        assertEquals(setOf(untouched, split), seen.toSet())
        assertEquals(split, seen.last())
    }

    /** The other nodes hear of the new end and may then take the old range from this node. Without the split, it would delete the new range as well. */
    @Test
    fun `a split is durable before anyone can see the new end`() {
        state
        database.sync()
        state.split(2)

        val copy = directory.resolve("copy")
        database.copyAfterPowerLoss(original, copy)
        NodeDatabase.open(copy).use { assertEquals(listOf(state.range, upper), rangesIn(it)) }
    }

    @Test
    fun `a view goes on with the ranges that were cut off, each as of its own entry`() {
        state.split(2)
        val newState = AppliedState(database, upper).apply { put(2, "n") }
        newState.applyEmpty(3)

        checkNotNull(state.openView(end = null)).use { view ->
            state.put(3, "b")
            newState.put(4, "x")
            newState.split(5, "t", newRangeId = 78)

            val expected = listOf(
                StatePart(1, appliedIndex = 2, entries("a", "g"), nextKey = bytes("m")),
                StatePart(77, appliedIndex = 3, entries("m", "n", "z"), nextKey = null),
            )
            assertEquals(expected, listOf(Bytes.EMPTY, bytes("m")).map { view.read(it, maxBytes = 10_000) })
        }
    }

    @Test
    fun `there is no view of keys whose state the node cannot tell`() {
        assertEquals(null, state.openView(bytes("m")), "this node has not applied the split at the end of the view")

        state.split(2)
        val newState = AppliedState(database, upper)
        newState.replaceEntries(emptyList())

        assertEquals(null, state.openView(end = null), "the data after the split is half replaced")
        checkNotNull(state.openView(bytes("m"))).close()
    }

    @Test
    fun `a view of what is held ends where the first missing range starts`() {
        state.split(2)
        AppliedState(database, upper).apply { split(2, "t", newRangeId = 78) }
        WriteBatch().use { batch ->
            AppliedState(database, upper.copy(id = 78, start = bytes("t"))).delete(batch)
            database.write(batch)
        }

        assertEquals(null, state.openView(end = null))
        checkNotNull(state.openView(end = null, DataScope.WHAT_IS_HELD)).use { view ->
            val last = view.read(bytes("m"), maxBytes = 10_000)
            assertEquals(listOf(77L, null, bytes("t")), listOf(last.rangeId, last.nextKey, last.viewEnd))
        }
    }

    @Test
    fun `data from after two splits replaces everything and brings the new ranges`() {
        val received = receive()

        state.replaceWith(received.own, index = 20, received.following) { batch, range -> batch.put(database.metadata, range.storageKey(MARKER), byteArrayOf(1)) }

        assertEquals(received.ranges.drop(1), added)
        assertEquals(received.ranges, rangesIn(database))
        assertEquals(received.contents, contentsOf(database))
        assertEquals(listOf(false, true, true), received.ranges.map { hasMarker(database, it) })
    }

    /** The node applied the later one of two splits from the log while the data was on its way. */
    @Test
    fun `data does not touch a range that this node has cut off itself`() {
        val received = receive()
        state.split(2, "t", newRangeId = 9)
        val own = AppliedState(database, added.single()).apply { put(2, "zz") }
        added.clear()

        state.replaceWith(received.own, index = 20, received.following)

        assertEquals(listOf(received.ranges[1]), added)
        assertEquals(received.ranges, rangesIn(database))
        assertEquals(received.contents.take(2) + (2L to listOf("z", "zz")), contentsOf(database))
        assertEquals(2, own.appliedIndex)
    }

    @Test
    fun `a node gives up the keys behind data that ends early`() {
        val received = receive()

        state.replaceWith(received.own, index = 20, received.following.take(1), cutAt = bytes("t"))

        assertEquals(received.ranges.take(2), rangesIn(database))
        assertEquals(received.contents.take(2), contentsOf(database))
        assertEquals(listOf("a", "b", "n"), database.rocks.newIterator(database.dataOf(KeyRange.ALL)).use { keys ->
            keys.seekToFirst()
            generateSequence { if (keys.isValid) keys.key().decodeToString().also { keys.next() } else null }.toList()
        })
    }

    /** This node can apply more splits while the data is on its way. */
    @Test
    fun `data that ends early does not take back a later split`() {
        val received = receive()
        state.split(2, "f", newRangeId = 9)

        state.replaceWith(received.own, index = 20, cutAt = bytes("t"))

        assertEquals(KeyRange.ALL.copy(end = bytes("f")), rangesIn(database).first())
    }

    @Test
    fun `a power loss while data from after a split replaces a range leaves work that can run again`() {
        val received = receive()
        state.replaceEntries(listOf(received.own) + received.following.map { database.receivedDirectory.resolve(checkNotNull(it.fileName)) })
        val copy = directory.resolve("copy")
        database.copyAfterPowerLoss(original, copy)

        NodeDatabase.open(copy).use { recovered ->
            assertEquals(listOf(LocalRange(KeyRange.ALL, isHalfReplaced = true)), RangeList.read(recovered))
            val state = AppliedState(recovered, KeyRange.ALL)
            assertEquals(1, state.appliedIndex)
            assertFailsWith<IllegalStateException>("the data is half replaced") { state.get(bytes("a")) }

            state.replaceWith(copy.resolve("received").resolve(received.own.name), index = 20, received.following)

            assertEquals(received.ranges, rangesIn(recovered))
            assertEquals(received.contents, contentsOf(recovered))
        }
    }

    /** What another node sends after splits at "m" and "t". It has deleted the keys "g" and "m" meanwhile. */
    private fun receive(): Received {
        state
        val ranges = listOf(KeyRange.ALL.copy(end = bytes("m")), KeyRange(77, bytes("m"), bytes("t")), KeyRange(9, bytes("t"), end = null))
        val keys = listOf(listOf("a", "b"), listOf("n"), listOf("z"))
        val files = keys.mapIndexed { number, own ->
            database.receivedDirectory.resolve(ReceivedFile.nameOf(KeyRange.ALL, transferId = 1, number)).also { path ->
                ReceivedFile(path).run {
                    append(entries(*own.toTypedArray()))
                    finish()
                }
            }
        }
        val following = listOf(1, 2).map { ReceivedRange(ranges[it].id, ranges[it].start, appliedIndex = 10L * it, files[it].name, members) }

        return Received(files[0], following, ranges, listOf(20L, 10L, 20L).zip(keys))
    }

    /** The [contents] are the index and the keys of each range once the data is installed. */
    private class Received(val own: Path, val following: List<ReceivedRange>, val ranges: List<KeyRange>, val contents: List<Pair<Long, List<String>>>)

    private fun describe(database: NodeDatabase) = rangesIn(database).map { range ->
        val state = AppliedState(database, range)
        assertEquals(if (range.start == Bytes.EMPTY && range.end == null) listOf("a", "g", "m", "z") else if (range.end == null) listOf("m", "z") else listOf("a", "g"), keysOf(state))

        "${range.label} up to entry ${state.appliedIndex}, first Raft state: ${hasMarker(database, range)}"
    }

    private fun hasMarker(database: NodeDatabase, range: KeyRange) = database.rocks.get(database.metadata, range.storageKey(MARKER)) != null

    private fun logOf(directory: Path): Path = directory.listDirectoryEntries().filter { it.extension == "log" }.maxBy { it.name }

    private fun rangesIn(database: NodeDatabase) = RangeList.read(database).onEach { assertEquals(false, it.isHalfReplaced) }.map { it.range }

    private fun contentsOf(database: NodeDatabase) = rangesIn(database).map { AppliedState(database, it) }.map { it.appliedIndex to keysOf(it) }

    private fun keysOf(state: AppliedState): List<String> =
        state.scan(Scan(state.range.start, end = null, limit = 100)).entries.map { it.key.toByteArray().decodeToString() }

    private fun AppliedState.put(index: Long, vararg keys: String) = apply(index, Write(keys.map { Mutation.Put(bytes(it), bytes("value")) }))

    private fun AppliedState.split(
        index: Long,
        key: String = "m",
        newRangeId: Long = 77,
        addRaftState: (WriteBatch, KeyRange) -> Unit = { _, _ -> },
    ) = split(index, bytes(key), newRangeId, addRaftState)

    private fun entries(vararg keys: String) = keys.map { Entry(bytes(it), bytes("value")) }

    private fun bytes(text: String) = Bytes.ofUtf8(text)

    private companion object {
        val MARKER = "marker".encodeToByteArray()
    }
}
