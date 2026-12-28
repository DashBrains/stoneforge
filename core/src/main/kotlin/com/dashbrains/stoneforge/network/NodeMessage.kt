package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.storage.NodeList

/** What a node tells another node as a whole. No replica takes part in it. */
internal sealed interface NodeMessage {

    /** Whether the receiver handles the message before it judges the sender, and also if it then refuses the sender. */
    val isForAnyone: Boolean

    /** The newest list that the sender knows. It can be what tells the receiver that the sender belongs to the cluster. */
    data class Nodes(val list: NodeList) : NodeMessage {
        override val isForAnyone get() = true
    }
}

/** Converts what nodes tell each other to and from the messages on the network. */
internal object NodeMessageCodec {

    fun encode(message: NodeMessage): PeerMessage = when (message) {
        is NodeMessage.Nodes -> PeerMessage.newBuilder().setNodeList(message.list.toRecord()).build()
    }

    /** Returns `null` for a message to a replica. */
    fun decode(message: PeerMessage): NodeMessage? = when (message.contentCase) {
        PeerMessage.ContentCase.NODE_LIST -> NodeMessage.Nodes(NodeList.of(message.nodeList))
        else -> null
    }
}
