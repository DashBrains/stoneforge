package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.MoveRequestMessage
import com.dashbrains.stoneforge.network.proto.ReplacementAnswerMessage
import com.dashbrains.stoneforge.network.proto.ReplacementDoneMessage
import com.dashbrains.stoneforge.network.proto.ReplacementRequestMessage
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.toByteString
import com.dashbrains.stoneforge.raft.toBytes

internal object ReplacementMessageCodec {
    fun encode(request: ReplicaMessage.MembersRequest, plan: Replacement): ReplacementRequestMessage = ReplacementRequestMessage.newBuilder()
        .setCallId(request.callId)
        .setOldNodeId(plan.old)
        .setNewNodeId(plan.new)
        .setMembersIndex(request.membersIndex)
        .build()

    fun encode(request: ReplicaMessage.MembersRequest, plan: Move): MoveRequestMessage = MoveRequestMessage.newBuilder()
        .setCallId(request.callId)
        .setFromNodeId(plan.from)
        .setToNodeId(plan.to)
        .setMembersIndex(request.membersIndex)
        .build()

    fun decode(request: ReplacementRequestMessage): ReplicaMessage.MembersRequest = with(request) {
        ReplicaMessage.MembersRequest(callId, Replacement(oldNodeId, newNodeId), membersIndex)
    }

    fun decode(request: MoveRequestMessage): ReplicaMessage.MembersRequest = with(request) {
        ReplicaMessage.MembersRequest(callId, Move(fromNodeId, toNodeId), membersIndex)
    }

    fun encode(answer: ReplicaMessage.MembersAnswer): ReplacementAnswerMessage {
        val encoded = ReplacementAnswerMessage.newBuilder().setCallId(answer.callId)

        when (val step = answer.step) {
            is MembersStep.AddLearner -> encoded.setAddLearner(step.nodeId)
            is MembersStep.Promote -> encoded.setPromote(step.nodeId)
            is MembersStep.Remove -> encoded.setRemove(step.nodeId)
            is MembersStep.Wait -> encoded.setWaitReason(step.reason)
            is MembersStep.Refused -> encoded.setRefusal(step.reason)
            is MembersStep.Done -> {
                val done = ReplacementDoneMessage.newBuilder()
                step.end?.let { done.setEnd(it.toByteString()) }
                encoded.setDoneUpTo(done)
            }
        }

        return encoded.build()
    }

    fun decode(answer: ReplacementAnswerMessage): ReplicaMessage.MembersAnswer = with(answer) {
        val step = when (stepCase) {
            ReplacementAnswerMessage.StepCase.ADD_LEARNER -> MembersStep.AddLearner(addLearner)
            ReplacementAnswerMessage.StepCase.PROMOTE -> MembersStep.Promote(promote)
            ReplacementAnswerMessage.StepCase.REMOVE -> MembersStep.Remove(remove)
            ReplacementAnswerMessage.StepCase.WAIT_REASON -> MembersStep.Wait(waitReason)
            ReplacementAnswerMessage.StepCase.REFUSAL -> MembersStep.Refused(refusal)
            ReplacementAnswerMessage.StepCase.DONE_UP_TO -> MembersStep.Done(if (doneUpTo.hasEnd()) doneUpTo.end.toBytes() else null)
            ReplacementAnswerMessage.StepCase.STEP_NOT_SET, null -> throw IllegalArgumentException("unknown replacement step")
        }

        ReplicaMessage.MembersAnswer(callId, step)
    }
}
