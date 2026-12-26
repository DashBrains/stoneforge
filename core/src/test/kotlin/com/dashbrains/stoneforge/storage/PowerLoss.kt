package com.dashbrains.stoneforge.storage

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Copies this database's files to [target] as a power loss would leave them.
 *
 * RocksDB holds unsynced writes in process memory, so the files on disk do not contain them. That
 * is true only up to its write buffer of 1 MiB, so keep the unsynced data in a test well below it.
 */
internal fun NodeDatabase.copyAfterPowerLoss(source: Path, target: Path) {
    Files.createDirectory(target)
    rocks.pauseBackgroundWork()

    try {
        Files.walk(source).use { paths ->
            paths.filter { it != source && it.name != "LOCK" }.forEach { Files.copy(it, target.resolve(source.relativize(it))) }
        }
    } finally {
        rocks.continueBackgroundWork()
    }
}
