package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.RangeHoldingsAckMessage
import com.dashbrains.stoneforge.range.RangeHolding
import com.dashbrains.stoneforge.storage.NodeList

/** What a node tells another node as a whole. No replica takes part in it. */
internal sealed interface NodeMessage {

    /** Whether the receiver handles the message before it judges the sender, and also if it then refuses the sender. */
    val isForAnyone: Boolean

    /** The newest list that the sender knows. It can be what tells the receiver that the sender belongs to the cluster. */
    data class Nodes(val list: NodeList) : NodeMessage {
        override val isForAnyone get() = true
    }

    /**
     * What the sender holds, or how that has changed since the last report that the receiver confirmed. Each
     * part of a report can travel in a separate envelope. A new [incarnation] means that the sender has restarted.
     */
    data class Holdings(
        val incarnation: Long,
        val revision: Long,
        val part: Int,
        val parts: Int,
        val full: Boolean,
        val reports: List<RangeHolding>,
        val removed: Set<Long> = emptySet(),
    ) : NodeMessage {
        override val isForAnyone get() = false
    }

    /** The sender has every part of the report with this [revision]. */
    data class HoldingsAck(val incarnation: Long, val revision: Long) : NodeMessage {
        override val isForAnyone get() = false
    }
}

/** Converts what nodes tell each other to and from the messages on the network. */
internal object NodeMessageCodec {

    fun encode(message: NodeMessage): PeerMessage {
        val encoded = PeerMessage.newBuilder()

        when (message) {
            is NodeMessage.Nodes -> encoded.setNodeList(message.list.toRecord())
            is NodeMessage.Holdings -> encoded.setRangeHoldings(HoldingsCodec.encode(message))
            is NodeMessage.HoldingsAck -> encoded.setRangeHoldingsAck(
                RangeHoldingsAckMessage.newBuilder().setIncarnation(message.incarnation).setRevision(message.revision),
            )
        }

        return encoded.build()
    }

    /** Returns `null` for a message to a replica. */
    fun decode(message: PeerMessage): NodeMessage? = when (message.contentCase) {
        PeerMessage.ContentCase.NODE_LIST -> NodeMessage.Nodes(NodeList.of(message.nodeList))
        PeerMessage.ContentCase.RANGE_HOLDINGS -> HoldingsCodec.decode(message.rangeHoldings)
        PeerMessage.ContentCase.RANGE_HOLDINGS_ACK -> message.rangeHoldingsAck.run { NodeMessage.HoldingsAck(incarnation, revision) }
        else -> null
    }
}
