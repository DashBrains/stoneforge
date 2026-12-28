package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.range.MissingReplicas
import com.dashbrains.stoneforge.range.NewReplica
import com.dashbrains.stoneforge.range.RangeHolding
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A node that becomes a member of a range later has a replica of it before it has the data. */
class FirstDataTest {

    @TempDir
    lateinit var directory: Path

    private val range = KeyRange(id = 7, Bytes.ofUtf8("c"), end = Bytes.ofUtf8("x"))
    private val members = GroupMembers.first(setOf("n1", "n2", "n3"), voting = setOf("n1", "n2", "n3"))
    private val original by lazy { directory.resolve("original") }
    private val database by lazy { NodeDatabase.open(original) }
    private var changes = 0
    private val state by lazy {
        MissingReplicas.store(database, listOf(NewReplica(RangeHolding(range, members, members, membersIndex = 9, leader = "n1", term = 3), number = 9)))
        AppliedState(database, range, onDataChanged = { changes++ })
    }

    @AfterTest
    fun close() = database.close()

    @Test
    fun `a replica without data answers nothing and has nothing to pass on`() {
        assertFalse(state.hasData)
        assertFailsWith<IllegalStateException>("a missing key is not an absent one") { state.get(range.start) }
        assertNull(state.openView(range.end))
        assertNull(state.openView(range.end, DataScope.ONLY_RANGE))
    }

    /** The range was split on the leader after the report that made this node open it. */
    @Test
    fun `the first data brings the end of the range as well`() {
        val end = Bytes.ofUtf8("m")

        state.fillWith(received("c", "d"), index = 40, end)

        assertEquals(range.copy(end = end), state.range)
        assertEquals(listOf(LocalRange(state.range, number = 9)), RangeList.read(database))
        assertEquals(40, state.appliedIndex)
        assertEquals(listOf("c", "d"), keysOf(state))
        assertEquals(1, changes)
        assertFailsWith<IllegalStateException>("newer data could be lost") { state.fillWith(null, index = 41, end) }
    }

    @Test
    fun `an empty range has data as well once it arrives`() {
        state.fillWith(file = null, index = 1, range.end)

        assertTrue(state.hasData)
        assertNull(state.get(range.start))
    }

    @Test
    fun `a power loss leaves either no data or all of it`() {
        val file = received("c", "d")
        state.replaceEntries(listOf(file))
        val between = copyNow("between")
        state.fillWith(file = null, index = 40, range.end)
        val after = copyNow("after")

        NodeDatabase.open(between).use { recovered ->
            assertEquals(listOf(LocalRange(range, number = 9, isHalfReplaced = true, awaitsData = true)), RangeList.read(recovered))
            val state = AppliedState(recovered, range)
            assertFalse(state.hasData)

            state.fillWith(between.resolve("received").resolve(file.fileName), index = 45, range.end)
            assertEquals(listOf("c", "d"), keysOf(state))
        }
        NodeDatabase.open(after).use { recovered -> assertEquals(40, AppliedState(recovered, range).appliedIndex) }
    }

    private fun received(vararg keys: String): Path = database.receivedDirectory.resolve(ReceivedFile.nameOf(range, transferId = 1, 0)).also { path ->
        ReceivedFile(path).run {
            append(keys.map { Entry(Bytes.ofUtf8(it), Bytes.EMPTY) })
            finish()
        }
    }

    private fun copyNow(name: String): Path = directory.resolve(name).also { database.copyAfterPowerLoss(original, it) }

    private fun keysOf(state: AppliedState) = state.scan(Scan(state.range.start, end = null, limit = 100)).entries.map { it.key.toByteArray().decodeToString() }
}
