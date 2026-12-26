package com.dashbrains.stoneforge.storage

import org.junit.jupiter.api.io.TempDir
import org.rocksdb.Statistics
import org.rocksdb.TickerType
import org.rocksdb.WriteBatch
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class NodeDatabaseTest {

    @TempDir
    lateinit var directory: Path

    /** Copying files cannot show this, because a copy also sees data that only reached the operating system. */
    @Test
    fun `sync forces the write-ahead log to disk and a write alone does not`() {
        Statistics().use { statistics ->
            NodeDatabase.open(directory, statistics).use { database ->
                val before = statistics.getTickerCount(TickerType.WAL_FILE_SYNCED)

                WriteBatch().use { batch ->
                    batch.put(database.userData, byteArrayOf(1), byteArrayOf(1))
                    database.write(batch)
                }
                assertEquals(before, statistics.getTickerCount(TickerType.WAL_FILE_SYNCED))

                database.sync()
                assertEquals(before + 1, statistics.getTickerCount(TickerType.WAL_FILE_SYNCED))
            }
        }
    }
}
