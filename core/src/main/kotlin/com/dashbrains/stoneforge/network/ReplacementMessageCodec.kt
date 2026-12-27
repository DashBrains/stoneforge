package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.ReplacementAnswerMessage
import com.dashbrains.stoneforge.network.proto.ReplacementRequestMessage
import com.dashbrains.stoneforge.network.proto.VotersMessage
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.proto.PeerAddressRecord
import java.net.InetSocketAddress

internal object ReplacementMessageCodec {
    fun encode(request: ReplicaMessage.ReplacementRequest): ReplacementRequestMessage = ReplacementRequestMessage.newBuilder()
        .setCallId(request.callId)
        .setOldNodeId(request.replacement.old)
        .setNewNode(addressOf(request.replacement.new, request.replacement.address))
        .setMembersIndex(request.membersIndex)
        .build()

    fun decode(request: ReplacementRequestMessage): ReplicaMessage.ReplacementRequest = with(request) {
        ReplicaMessage.ReplacementRequest(callId, Replacement(oldNodeId, newNode.nodeId, newNode.address()), membersIndex)
    }

    fun encode(answer: ReplicaMessage.ReplacementAnswer): ReplacementAnswerMessage {
        val encoded = ReplacementAnswerMessage.newBuilder().setCallId(answer.callId)

        when (val step = answer.step) {
            is ReplacementStep.AddLearner -> encoded.setAddLearner(addressOf(step.nodeId, step.address))
            is ReplacementStep.Promote -> encoded.setPromote(step.nodeId)
            is ReplacementStep.Remove -> encoded.setRemove(step.nodeId)
            is ReplacementStep.Wait -> encoded.setWaitReason(step.reason)
            is ReplacementStep.Refused -> encoded.setRefusal(step.reason)
            ReplacementStep.Done -> encoded.setDone(true)
            is ReplacementStep.NotReplaced -> encoded.setNotReplaced(VotersMessage.newBuilder().addAllNodeIds(step.voters))
        }

        return encoded.build()
    }

    fun decode(answer: ReplacementAnswerMessage): ReplicaMessage.ReplacementAnswer = with(answer) {
        val step = when (stepCase) {
            ReplacementAnswerMessage.StepCase.ADD_LEARNER -> ReplacementStep.AddLearner(addLearner.nodeId, addLearner.address())
            ReplacementAnswerMessage.StepCase.PROMOTE -> ReplacementStep.Promote(promote)
            ReplacementAnswerMessage.StepCase.REMOVE -> ReplacementStep.Remove(remove)
            ReplacementAnswerMessage.StepCase.WAIT_REASON -> ReplacementStep.Wait(waitReason)
            ReplacementAnswerMessage.StepCase.REFUSAL -> ReplacementStep.Refused(refusal)
            ReplacementAnswerMessage.StepCase.DONE -> ReplacementStep.Done
            ReplacementAnswerMessage.StepCase.NOT_REPLACED -> ReplacementStep.NotReplaced(notReplaced.nodeIdsList.toSet())
            ReplacementAnswerMessage.StepCase.STEP_NOT_SET, null -> throw IllegalArgumentException("unknown replacement step")
        }

        ReplicaMessage.ReplacementAnswer(callId, step)
    }

    private fun addressOf(nodeId: String, address: InetSocketAddress): PeerAddressRecord = PeerAddressRecord.newBuilder()
        .setNodeId(nodeId)
        .setHost(address.hostString)
        .setPort(address.port)
        .build()

    private fun PeerAddressRecord.address() = InetSocketAddress.createUnresolved(host, port)
}
