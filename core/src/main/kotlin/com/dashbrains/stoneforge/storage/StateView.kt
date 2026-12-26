package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.entrySize
import org.rocksdb.ReadOptions

/** The user data of [range] as it was after the entry at [appliedIndex]. Later writes do not change it. */
internal class StateView(private val database: NodeDatabase, private val range: KeyRange, val appliedIndex: Long) : AutoCloseable {

    private val snapshot = database.openSnapshot()

    /** Reads the entries of the range from [start] on, at least one if there is any, and stops once they reach [maxBytes]. */
    fun read(start: Bytes, maxBytes: Int): StatePart {
        val entries = mutableListOf<Entry>()
        var size = 0L

        ReadOptions().setSnapshot(snapshot).use { options ->
            database.rocks.newIterator(database.userData, options).use { iterator ->
                iterator.seek(maxOf(start, range.start).toByteArray())

                while (iterator.isValid) {
                    val key = Bytes.of(iterator.key())
                    if (key !in range) break
                    if (size >= maxBytes) return StatePart(entries, nextKey = key)

                    val value = Bytes.of(iterator.value())
                    entries += Entry(key, value)
                    size += entrySize(key, value)
                    iterator.next()
                }

                iterator.status()
            }
        }

        return StatePart(entries, nextKey = null)
    }

    override fun close() = database.releaseSnapshot(snapshot)
}

/** Consecutive entries of a [StateView]. [nextKey] is `null` after the last entry. */
internal data class StatePart(val entries: List<Entry>, val nextKey: Bytes?)
