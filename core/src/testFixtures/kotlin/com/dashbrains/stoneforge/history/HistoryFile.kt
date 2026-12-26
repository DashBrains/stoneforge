package com.dashbrains.stoneforge.history

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import java.io.FileOutputStream
import java.nio.file.Path
import java.util.HexFormat
import kotlin.io.path.readText

private const val STARTED = "started"
private const val ANSWERED = "answered"
private const val OUTCOME_UNKNOWN = "outcome-unknown"
private const val HAD_NO_EFFECT = "had-no-effect"
private const val ABSENT = "~"
private const val CROSSED_RANGES = "crossed-ranges"

/**
 * Records the calls of one process, one line for each start and each end. Every line goes to the
 * operating system at once, so the file survives when the process is killed.
 *
 * Times come from [System.nanoTime]. All processes of one machine share that clock on Linux and
 * macOS, so calls from several files can be put in order.
 */
class HistoryFile(path: Path) {

    private val file = FileOutputStream(path.toFile())
    private var callCount = 0

    /** Call this before the request is sent. Returns the number of the call. */
    @Synchronized
    fun started(request: Request): Int {
        val number = callCount++
        append(STARTED, number, System.nanoTime(), encode(request))

        return number
    }

    fun answered(number: Int, response: Any?) = append(ANSWERED, number, System.nanoTime(), encodeResponse(response))

    fun outcomeUnknown(number: Int) = append(OUTCOME_UNKNOWN, number)

    fun hadNoEffect(number: Int) = append(HAD_NO_EFFECT, number)

    @Synchronized
    private fun append(vararg fields: Any) = file.write(fields.joinToString("\t", postfix = "\n").toByteArray())

    companion object {
        /** Reads what the process has recorded so far. A call without an answer has no [Call.end]. */
        fun read(path: Path): List<Call> {
            val calls = LinkedHashMap<String, Call>()

            // The process may be in the middle of its last line.
            for (line in path.readText().substringBeforeLast("\n", missingDelimiterValue = "").lineSequence().filter { it.isNotEmpty() }) {
                val fields = line.split("\t")
                val number = fields[1]
                when (fields[0]) {
                    STARTED -> calls[number] = Call(decodeRequest(fields.drop(3)), start = fields[2].toLong())
                    ANSWERED -> calls.getValue(number).let { call ->
                        call.response = decodeResponse(call.request, fields.drop(3))
                        call.end = fields[2].toLong()
                    }
                    OUTCOME_UNKNOWN -> calls.getValue(number).isOutcomeUnknown = true
                    HAD_NO_EFFECT -> calls -= number
                    else -> error("unknown line in $path: $line")
                }
            }

            return calls.values.toList()
        }

        private fun encode(request: Request): String = when (request) {
            is Request.Get -> "get\t${word(request.key)}"
            is Request.ReadPage -> "scan\t${word(request.scan.start)}\t${word(request.scan.end)}\t${request.scan.limit}"
            is Request.Apply -> {
                val mutations = request.write.mutations.map { it.key to (it as? Mutation.Put)?.value }
                "write\t${pairs(mutations)}\t${pairs(request.write.conditions.map { it.key to it.expectedValue })}"
            }
            is Request.Split -> "split\t${word(request.key)}"
        }

        private fun decodeRequest(fields: List<String>): Request = when (fields[0]) {
            "get" -> Request.Get(checkNotNull(bytes(fields[1])))
            "scan" -> Request.ReadPage(Scan(checkNotNull(bytes(fields[1])), bytes(fields[2]), fields[3].toInt()))
            "write" -> {
                val mutations = pairs(fields[1]).map { (key, value) -> if (value == null) Mutation.Delete(key) else Mutation.Put(key, value) }
                Request.Apply(Write(mutations, pairs(fields[2]).map { (key, value) -> Condition(key, value) }))
            }
            "split" -> Request.Split(checkNotNull(bytes(fields[1])))
            else -> error("unknown request $fields")
        }

        private fun encodeResponse(response: Any?): String = when (response) {
            is Bytes? -> word(response)
            is ScanPage -> "${pairs(response.entries.map { it.key to it.value })}\t${word(response.nextKey)}"
            is WriteResult.Applied -> ABSENT
            is WriteResult.ConditionFailed -> word(response.key)
            is CrossedRanges -> "$CROSSED_RANGES\t${word(response.splitKey)}"
            else -> error("unknown response $response")
        }

        private fun decodeResponse(request: Request, fields: List<String>): Any? = when (request) {
            is Request.Get -> bytes(fields[0])
            is Request.ReadPage -> ScanPage(pairs(fields[0]).map { (key, value) -> Entry(key, checkNotNull(value)) }, bytes(fields[1]))
            is Request.Apply -> when (fields[0]) {
                ABSENT -> WriteResult.Applied
                CROSSED_RANGES -> CrossedRanges(checkNotNull(bytes(fields[1])))
                else -> WriteResult.ConditionFailed(checkNotNull(bytes(fields[0])))
            }
            is Request.Split -> WriteResult.Applied
        }

        /** Hexadecimal keeps every byte, so a corrupt answer stays corrupt in the file. */
        private fun word(bytes: Bytes?): String = if (bytes == null) ABSENT else HexFormat.of().formatHex(bytes.toByteArray())

        private fun bytes(word: String): Bytes? = if (word == ABSENT) null else Bytes.of(HexFormat.of().parseHex(word))

        private fun pairs(pairs: List<Pair<Bytes, Bytes?>>): String = pairs.joinToString(",") { (key, value) -> "${word(key)}=${word(value)}" }

        private fun pairs(text: String): List<Pair<Bytes, Bytes?>> = text.split(",").filter { it.isNotEmpty() }
            .map { pair -> checkNotNull(bytes(pair.substringBefore("="))) to bytes(pair.substringAfter("=")) }
    }
}
