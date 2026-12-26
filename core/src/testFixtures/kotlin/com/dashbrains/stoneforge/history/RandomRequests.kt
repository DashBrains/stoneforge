package com.dashbrains.stoneforge.history

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.Write
import java.util.Random

/** Random reads and writes that compete for a few keys, so that a wrong order soon shows in an answer. */
class RandomRequests(private val random: Random, private val valuePrefix: String = "v") {

    private val keys = listOf("a", "b", "c").map(Bytes::ofUtf8)
    private var valueCount = 0

    /** Reads every key that [next] uses. */
    val readEverything = Request.ReadPage(Scan(keys.first(), END, limit = 1_000))

    /** Returns a request, which may require a key to hold [seenValue]. */
    fun next(seenValue: Bytes?): Request = when (random.nextInt(10)) {
        0, 1, 2 -> Request.Get(keys.random())
        3 -> Request.ReadPage(Scan(keys.first(), END, limit = 1 + random.nextInt(keys.size)))
        4, 5, 6 -> Request.Apply(Write(listOf(Mutation.Put(keys.random(), newValue()))))
        7 -> Request.Apply(Write(listOf(Mutation.Delete(keys.random()))))
        8 -> newValue().let { value -> Request.Apply(Write(keys.map { Mutation.Put(it, value) })) }
        else -> Request.Apply(
            Write(listOf(Mutation.Put(keys.random(), newValue())), listOf(Condition(keys.random(), seenValue))),
        )
    }

    /** Values are unique for each [valuePrefix], so a read identifies the write it saw. */
    private fun newValue(): Bytes = Bytes.ofUtf8("$valuePrefix${valueCount++}")

    private fun List<Bytes>.random(): Bytes = this[random.nextInt(size)]

    private companion object {
        val END = Bytes.ofUtf8("d")
    }
}
