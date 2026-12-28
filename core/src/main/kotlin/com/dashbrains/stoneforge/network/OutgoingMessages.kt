package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerMessage

/** Messages that leave together end with the one that brings them to this size. Even with the largest one they fit [MAX_MESSAGE_BYTES]. */
private const val MAX_GROUP_BYTES = 1024 * 1024

/**
 * The messages that wait for one connection. A thread of its own passes them to [write] in order, so
 * that a range does not spend its time on the network.
 *
 * Everything that waits when the thread is ready leaves together. A busy node thus sends fewer and larger
 * messages, and a message that comes alone waits for nothing.
 */
internal class OutgoingMessages(private val maxWaitingBytes: Int, private val write: (List<PeerMessage>) -> Unit) {

    private val waiting = ArrayDeque<PeerMessage>()
    private var waitingBytes = 0L

    /** Whether a thread takes the messages. It ends when none is left. */
    private var isWriting = false

    /** Returns false, and drops the [message], if too much waits already. */
    fun add(message: PeerMessage): Boolean {
        val size = message.serializedSize

        synchronized(this) {
            if (waitingBytes >= maxWaitingBytes) return false

            waiting += message
            waitingBytes += size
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

        val group = mutableListOf<PeerMessage>()
        var size = 0L
        while (waiting.isNotEmpty() && size < MAX_GROUP_BYTES) {
            val message = waiting.removeFirst()
            group += message
            size += message.serializedSize
        }
        waitingBytes -= size

        return group
    }
}
