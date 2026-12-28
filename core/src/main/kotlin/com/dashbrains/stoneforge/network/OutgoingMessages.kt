package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerMessage

/** Messages that leave together have at most this size. A larger message leaves alone. */
private const val MAX_GROUP_BYTES = 1024 * 1024

/** About what a small message takes up in memory beyond its content. Many small ones thus reach the limits as well. */
internal const val MESSAGE_OVERHEAD_BYTES = 512

/**
 * The messages that wait for one connection. A thread of its own passes them to [write] in order, so
 * that a range does not spend its time on the network.
 *
 * Everything that waits when the thread is ready leaves together. A busy node thus sends fewer and larger
 * messages, and a message that comes alone waits for nothing.
 *
 * [write] must not throw, or later messages would never leave.
 */
internal class OutgoingMessages(private val maxWaitingBytes: Int, private val write: (List<PeerMessage>) -> Unit) {

    private val waiting = ArrayDeque<PeerMessage>()
    private var waitingBytes = 0L

    /** Whether a thread takes the messages. It ends when none is left. */
    private var isWriting = false

    /** Returns false, and drops the [message], if too much waits already. */
    fun add(message: PeerMessage): Boolean {
        synchronized(this) {
            if (waitingBytes >= maxWaitingBytes) return false

            waiting += message
            waitingBytes += message.size
            if (isWriting) return true
            isWriting = true
        }

        Thread.startVirtualThread { while (true) write(takeGroup() ?: break) }

        return true
    }

    @Synchronized
    private fun takeGroup(): List<PeerMessage>? {
        if (waiting.isEmpty()) {
            isWriting = false
            return null
        }

        val group = mutableListOf(waiting.removeFirst())
        var size = group.first().size
        while (waiting.isNotEmpty() && size + waiting.first().size <= MAX_GROUP_BYTES) {
            val message = waiting.removeFirst()
            group += message
            size += message.size
        }
        waitingBytes -= size

        return group
    }

    private val PeerMessage.size: Long get() = serializedSize.toLong() + MESSAGE_OVERHEAD_BYTES
}
