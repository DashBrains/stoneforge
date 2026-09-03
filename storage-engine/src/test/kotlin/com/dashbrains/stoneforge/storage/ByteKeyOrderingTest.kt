package com.dashbrains.stoneforge.storage

import org.rocksdb.Options
import org.rocksdb.RocksDB
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ByteKeyOrderingTest {

    // Worked examples from the key-model architecture document.
    @Test
    fun `matches the key-model document's worked examples`() {
        assertTrue(UnsignedLexicographicByteArrayComparator.compare(byteArrayOf(0x61), byteArrayOf(0x61, 0x00)) < 0, "0x61 < 0x6100")
        assertTrue(UnsignedLexicographicByteArrayComparator.compare(byteArrayOf(0x7f), byteArrayOf(0x80.toByte())) < 0, "0x7f < 0x80")
        assertTrue(
            UnsignedLexicographicByteArrayComparator.compare(byteArrayOf(0xff.toByte()), byteArrayOf(0xff.toByte(), 0x00)) < 0,
            "0xff < 0xff00 (this only holds under *unsigned* byte comparison; a signed byte compare would put 0xff before 0x00 for the wrong reason but must still find 0xff shorter-prefix-sorts-first here)",
        )
    }

    @Test
    fun `ByteKey compareTo matches the raw comparator and provides structural equality`() {
        val a = ByteKey.of(byteArrayOf(0x61))
        val b = ByteKey.of(byteArrayOf(0x61, 0x00))
        assertTrue(a < b)
        assertEquals(ByteKey.of(byteArrayOf(1, 2, 3)), ByteKey.of(byteArrayOf(1, 2, 3)))
        assertEquals(ByteKey.of(byteArrayOf(1, 2, 3)).hashCode(), ByteKey.of(byteArrayOf(1, 2, 3)).hashCode())
    }

    @Test
    fun `ByteKey defensively copies so mutating the source or the returned array cannot change identity`() {
        val source = byteArrayOf(1, 2, 3)
        val key = ByteKey.of(source)
        source[0] = 99
        assertEquals(ByteKey.of(byteArrayOf(1, 2, 3)), key)

        val exported = key.toByteArray()
        exported[0] = 99
        assertEquals(ByteKey.of(byteArrayOf(1, 2, 3)), key)
    }

    /**
     * The acceptance-critical property test: our comparator's ordering must be
     * identical to RocksDB's actual default bytewise comparator, proven against a real
     * RocksDB instance rather than merely re-asserting our own algorithm.
     */
    @Test
    fun `ordering matches RocksDB's real default bytewise comparator across a generated key set`() {
        RocksDB.loadLibrary()
        val random = Random(42)
        val keys = generateSequence { randomKeyBytes(random) }
            .distinctBy { it.toList() }
            .take(500)
            .toList()

        val dbDir = Files.createTempDirectory("stoneforge-bytekey-ordering-test")
        val options = Options().setCreateIfMissing(true)
        RocksDB.open(options, dbDir.toString()).use { db ->
            keys.forEach { key -> db.put(key, byteArrayOf(0)) }

            val observedOrder = mutableListOf<ByteArray>()
            db.newIterator().use { iterator ->
                iterator.seekToFirst()
                while (iterator.isValid) {
                    observedOrder.add(iterator.key())
                    iterator.next()
                }
            }

            val expectedOrder = keys.sortedWith(UnsignedLexicographicByteArrayComparator)

            assertEquals(expectedOrder.size, observedOrder.size)
            expectedOrder.zip(observedOrder).forEachIndexed { index, (expected, actual) ->
                assertTrue(expected.contentEquals(actual), "mismatch at index $index: expected ${expected.toList()}, RocksDB observed ${actual.toList()}")
            }
        }
    }

    private fun randomKeyBytes(random: Random): ByteArray {
        val length = random.nextInt(0, 17)
        return ByteArray(length) { random.nextInt(0, 256).toByte() }
    }
}

class InternalKeyCodecTest {

    @Test
    fun `round-trips namespace and key losslessly`() {
        val namespace = ByteKey.of("meta".toByteArray())
        val key = ByteKey.of("range/42".toByteArray())

        val encoded = InternalKeyCodec.encode(namespace, key)
        val decoded = InternalKeyCodec.decode(encoded)

        assertEquals(namespace, decoded.namespace)
        assertEquals(key, decoded.key)
    }

    @Test
    fun `round-trips the empty namespace and empty key`() {
        val encoded = InternalKeyCodec.encode(ByteKey.EMPTY, ByteKey.EMPTY)
        val decoded = InternalKeyCodec.decode(encoded)
        assertEquals(ByteKey.EMPTY, decoded.namespace)
        assertEquals(ByteKey.EMPTY, decoded.key)
    }

    @Test
    fun `is collision-proof for the classic ambiguous-concatenation case`() {
        // Naive "namespace + key" concatenation would make these two distinct pairs
        // collide: "ab" + "c" == "a" + "bc" == "abc".
        val first = InternalKeyCodec.encode(ByteKey.of("ab".toByteArray()), ByteKey.of("c".toByteArray()))
        val second = InternalKeyCodec.encode(ByteKey.of("a".toByteArray()), ByteKey.of("bc".toByteArray()))
        assertNotEquals(first, second)
    }

    @Test
    fun `preserves within-namespace key order and keeps namespaces from interleaving`() {
        val namespaceA = ByteKey.of("a".toByteArray())
        val namespaceBB = ByteKey.of("bb".toByteArray())

        val aLow = InternalKeyCodec.encode(namespaceA, ByteKey.of("m".toByteArray()))
        val aHigh = InternalKeyCodec.encode(namespaceA, ByteKey.of("z".toByteArray()))
        val bbAny = InternalKeyCodec.encode(namespaceBB, ByteKey.of(byteArrayOf(0x00)))

        assertTrue(aLow < aHigh, "within namespace 'a', key order must be preserved")
        // Namespace "bb" has a different declared length than "a", so its entire
        // encoded range sits on one side regardless of key content -- it must not
        // interleave between aLow and aHigh.
        assertTrue(aHigh < bbAny || bbAny < aLow, "namespace 'bb' must not interleave between namespace 'a's keys")
    }

    @Test
    fun `rejects an internal key too short to carry a length prefix`() {
        assertTrue(
            runCatching { InternalKeyCodec.decode(ByteKey.of(byteArrayOf(1, 2))) }.isFailure,
            "expected decode to reject a key shorter than the length prefix itself",
        )
    }
}
