package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.network.proto.AppendRequest
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.RaftContent
import com.dashbrains.stoneforge.raft.ChangeResult
import com.dashbrains.stoneforge.raft.LogOperation
import com.dashbrains.stoneforge.raft.LogRecordCodec
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.raftGroupId
import com.dashbrains.stoneforge.raft.snapshotOffer
import com.dashbrains.stoneforge.raft.testMembers
import com.dashbrains.stoneforge.raft.toGroupMembers
import com.dashbrains.stoneforge.raft.toView
import com.dashbrains.stoneforge.range.RangeHolding
import com.dashbrains.stoneforge.storage.DataScope
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import com.dashbrains.stoneforge.storage.StatePart
import com.google.protobuf.ByteString
import io.microraft.MembershipChangeMode
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.message.AppendEntriesRequest
import io.microraft.model.message.InstallSnapshotRequest
import io.microraft.model.message.RaftMessage
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PeerMessageCodecTest {

    private val models = DefaultRaftModelFactory()
    private val sender = ReplicaId("n1", 7)
    private val key = Bytes.ofUtf8("key")
    private val members = GroupMembers(setOf(ReplicaId("n1", 0), ReplicaId("n4", 9)), voting = setOf(ReplicaId("n1", 0)))

    @Test
    fun `keeps every field of a Raft message`() {
        val messages = listOf<RaftMessage>(
            models.createAppendEntriesSuccessResponseBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3)
                .setLastLogIndex(5).setQuerySequenceNumber(6).setFlowControlSequenceNumber(7).build(),
            models.createAppendEntriesFailureResponseBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3)
                .setExpectedNextIndex(5).setQuerySequenceNumber(6).setFlowControlSequenceNumber(7).build(),
            models.createInstallSnapshotResponseBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3)
                .setSnapshotIndex(5).setRequestedSnapshotChunkIndex(1).setQuerySequenceNumber(6).setFlowControlSequenceNumber(7).build(),
            models.createPreVoteRequestBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3)
                .setLastLogTerm(2).setLastLogIndex(5).build(),
            models.createPreVoteResponseBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3).setGranted(true).build(),
            models.createVoteRequestBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3)
                .setLastLogTerm(2).setLastLogIndex(5).setSticky(true).build(),
            models.createVoteResponseBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3).setGranted(true).build(),
            models.createTriggerLeaderElectionRequestBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3)
                .setLastLogTerm(2).setLastLogIndex(5).build(),
            snapshotOffer("n1", snapshotIndex = 5, term = 3),
        )

        for (message in messages) {
            val received = overTheNetwork(ReplicaMessage.Raft(message, receiver = 5)) as ReplicaMessage.Raft
            assertEquals(message.toString(), received.message.toString())
        }
    }

    @Test
    fun `keeps log entries in order with their indexes`() {
        val operations = listOf(
            LogOperation.NewTerm,
            LogOperation.ApplyWrite(Write(listOf(Mutation.Put(key, Bytes.EMPTY)), listOf(Condition(key, null)))),
            LogOperation.ApplyWrite(Write(listOf(Mutation.Delete(key)), listOf(Condition(key, Bytes.EMPTY)))),
        )
        val request = models.createAppendEntriesRequestBuilder()
            .setGroupId(raftGroupId(1))
            .setSender(sender)
            .setTerm(4)
            .setPreviousLogTerm(2)
            .setPreviousLogIndex(9)
            .setCommitIndex(8)
            .setLogEntries(
                operations.mapIndexed { position, operation ->
                    models.createLogEntryBuilder().setIndex(10L + position).setTerm(3).setOperation(operation).build()
                },
            )
            .setQuerySequenceNumber(6)
            .setFlowControlSequenceNumber(7)
            .build()

        val received = (overTheNetwork(ReplicaMessage.Raft(request, receiver = 5)) as ReplicaMessage.Raft).message as AppendEntriesRequest

        assertEquals(request.toString(), received.toString())
        assertEquals(listOf(10L, 11L, 12L), received.logEntries.map { it.index })
        assertEquals(operations, received.logEntries.map { it.operation })
        for ((sent, arrived) in request.logEntries.zip(received.logEntries)) {
            val stored = LogRecordCodec.encodeAndKeep(sent.term, sent.operation as LogOperation)
            assertContentEquals(stored, LogRecordCodec.encodeAndKeep(arrived.term, arrived.operation as LogOperation))
        }
    }

    @Test
    fun `refuses a log entry that is not readable`() {
        val append = AppendRequest.newBuilder().addEntries(ByteString.copyFromUtf8("damaged"))
        val message = PeerMessage.newBuilder().setRangeId(1).setRaft(RaftContent.newBuilder().setTerm(1).setAppendRequest(append)).build()

        assertFailsWith<IllegalArgumentException> { PeerMessageCodec.decode("n1", message) }
    }

    @Test
    fun `tells the notice of a snapshot from the offer of its data`() {
        val notice = models.createInstallSnapshotRequestBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3)
            .setSenderLeader(true).setSnapshotTerm(2).setSnapshotIndex(5).setTotalSnapshotChunkCount(1).setSnapshotChunk(null)
            .setSnapshottedMembers(listOf(ReplicaId("n2", 0))).setGroupMembersView(testMembers)
            .setQuerySequenceNumber(6).setFlowControlSequenceNumber(7).build()

        val received = (overTheNetwork(ReplicaMessage.Raft(notice, receiver = 5)) as ReplicaMessage.Raft).message as InstallSnapshotRequest

        assertEquals(notice.toString(), received.toString())
        assertNull(received.snapshotChunk)
    }

    @Test
    fun `keeps every field of a data transfer`() {
        val entries = listOf(Entry(Bytes.EMPTY, key), Entry(key, Bytes.EMPTY))
        val messages = listOf(
            ReplicaMessage.DataRequest(-1, key, end = key),
            ReplicaMessage.DataRequest(-1, Bytes.EMPTY, end = null, DataScope.ONLY_RANGE),
            ReplicaMessage.DataRequest(-1, Bytes.EMPTY, end = null, DataScope.WHAT_IS_HELD),
            ReplicaMessage.Data(-1, viewId = -2, key, StatePart(-1, 5, entries, nextKey = key)),
            ReplicaMessage.Data(1, viewId = 2, Bytes.EMPTY, StatePart(1, 5, emptyList(), nextKey = null)),
            ReplicaMessage.Data(1, viewId = 2, key, StatePart(1, 0, emptyList(), nextKey = null, firstMembers = members)),
            ReplicaMessage.Data(1, viewId = 2, key, StatePart(1, 5, emptyList(), nextKey = null, viewEnd = key)),
            ReplicaMessage.DataExpired(Long.MIN_VALUE),
        )

        assertEquals(messages, messages.map(::overTheNetwork))
    }

    @Test
    fun `keeps the members wherever they travel`() {
        val change = LogOperation.MembersChange(members, ReplicaId("n4", 9), MembershipChangeMode.ADD_LEARNER)
        val entry = models.createLogEntryBuilder().setIndex(10).setTerm(3).setOperation(change).build()
        val append = models.createAppendEntriesRequestBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(4).setPreviousLogTerm(2)
            .setPreviousLogIndex(9).setCommitIndex(8).setLogEntries(listOf(entry)).setQuerySequenceNumber(6).setFlowControlSequenceNumber(7).build()
        val offer = models.createInstallSnapshotRequestBuilder().setGroupId(raftGroupId(1)).setSender(sender).setTerm(3)
            .setSenderLeader(true).setSnapshotTerm(2).setSnapshotIndex(5).setTotalSnapshotChunkCount(1).setSnapshotChunk(null)
            .setSnapshottedMembers(listOf(ReplicaId("n2", 0))).setGroupMembersView(members.toView(logIndex = 4))
            .setQuerySequenceNumber(6).setFlowControlSequenceNumber(7).build()
        val data = ReplicaMessage.Data(1, viewId = 2, key, StatePart(1, 5, emptyList(), nextKey = null, firstMembers = members))

        val receivedAppend = (overTheNetwork(ReplicaMessage.Raft(append, receiver = 5)) as ReplicaMessage.Raft).message as AppendEntriesRequest
        val receivedChange = receivedAppend.logEntries.single().operation as LogOperation.MembersChange
        val receivedOffer = (overTheNetwork(ReplicaMessage.Raft(offer, receiver = 5)) as ReplicaMessage.Raft).message as InstallSnapshotRequest
        val receivedData = overTheNetwork(data) as ReplicaMessage.Data

        assertEquals(change, receivedChange)
        for (received in listOf(receivedChange.result, receivedOffer.groupMembersView.toGroupMembers(), receivedData.part.firstMembers)) {
            assertEquals(members, received)
        }
    }

    @Test
    fun `keeps every field of a call that is passed to the leader`() {
        val write = Write(listOf(Mutation.Put(key, Bytes.EMPTY), Mutation.Delete(key)), listOf(Condition(key, null)))
        val messages = listOf(
            ReplicaMessage.ChangeRequest(-1, LogOperation.ApplyWrite(write)),
            ReplicaMessage.ChangeRequest(-1, LogOperation.Split(key, newRangeId = Long.MIN_VALUE)),
            ReplicaMessage.ChangeAnswer(Long.MIN_VALUE, ChangeResult.Done(WriteResult.Applied)),
            ReplicaMessage.ChangeAnswer(1, ChangeResult.Done(WriteResult.ConditionFailed(Bytes.EMPTY))),
            ReplicaMessage.ChangeAnswer(-1, ChangeResult.KeysMoved),
            ReplicaMessage.ReadIndexRequest(-1),
            ReplicaMessage.ReadIndex(-1, Long.MAX_VALUE),
            ReplicaMessage.CallFailed(-1, hadNoEffect = true),
            ReplicaMessage.CallFailed(-1, hadNoEffect = false),
        )

        assertEquals(messages, messages.map(::overTheNetwork))
    }

    @Test
    fun `a move request uses its own wire field and keeps the membership revision`() {
        val request = ReplicaMessage.MembersRequest(19, Move("n1", "n2"), membersIndex = 78)
        val encoded = PeerMessageCodec.encode(12, request)
        val received = PeerMessage.parseFrom(encoded.toByteArray())

        assertEquals(12L, received.rangeId)
        assertEquals(26, received.contentCase.number)
        assertEquals(PeerMessage.ContentCase.MOVE_REQUEST, received.contentCase)
        assertEquals(request, PeerMessageCodec.decode("n3", received))
    }

    @Test
    fun `keeps every other plan for the members of a range`() {
        for (plan in listOf(Removal("n1", isLost = true), Removal("n1", isLost = false), Replacement(old = null, "n4"))) {
            val request = ReplicaMessage.MembersRequest(19, plan, membersIndex = 78)
            assertEquals<ReplicaMessage>(request, overTheNetwork(request))
        }
    }

    @Test
    fun `keeps the request and every possible answer to a replacement step`() {
        val request = ReplicaMessage.MembersRequest(27, Replacement("n3", "n4"), membersIndex = 60)
        val steps = listOf(
            MembersStep.AddLearner("n4"),
            MembersStep.Promote("n4"),
            MembersStep.Remove("n3"),
            MembersStep.Wait("n4 does not have the data yet"),
            MembersStep.Refused("both n3 and n4 already vote in this range"),
            MembersStep.Done(end = null),
            MembersStep.Done(end = Bytes.EMPTY),
            MembersStep.Done(end = key),
        )

        assertEquals(PeerMessage.ContentCase.REPLACEMENT_REQUEST, PeerMessageCodec.encode(12, request).contentCase)
        assertEquals(request, overTheNetwork(request))
        for (step in steps) {
            val answer = ReplicaMessage.MembersAnswer(27, step)
            assertEquals(answer, overTheNetwork(answer))
        }
    }

    @Test
    fun `the largest part of a data transfer fits in a message`() {
        val largest = Bytes.of(ByteArray(Write.MAX_BYTES))
        val almostFull = List(1024) { Entry(key, Bytes.of(ByteArray(1024 - 40))) }
        val part = StatePart(-1, Long.MAX_VALUE, almostFull + Entry(largest, Bytes.EMPTY), nextKey = largest)

        val encoded = PeerMessageCodec.encode(1, ReplicaMessage.Data(-1, viewId = -1, largest, part))

        assertTrue(encoded.serializedSize < MAX_MESSAGE_BYTES, "${encoded.serializedSize} bytes")
    }

    @Test
    fun `a Raft message belongs to the group of its range`() {
        val vote = models.createVoteResponseBuilder().setGroupId(raftGroupId(7)).setSender(sender).setTerm(3).setGranted(true).build()
        val encoded = PeerMessageCodec.encode(7, ReplicaMessage.Raft(vote, receiver = 5))

        assertEquals(7, encoded.rangeId)
        assertEquals(raftGroupId(7), (PeerMessageCodec.decode("n1", encoded) as ReplicaMessage.Raft).message.groupId)
    }

    @Test
    fun `a Raft message names the replica that sent it and the one that it is for`() {
        val vote = models.createVoteResponseBuilder().setGroupId(raftGroupId(7)).setSender(sender).setTerm(3).setGranted(true).build()

        val received = overTheNetwork(ReplicaMessage.Raft(vote, receiver = 5)) as ReplicaMessage.Raft

        assertEquals(sender, received.message.sender)
        assertEquals(5, received.receiver)
    }

    @Test
    fun `refuses a message that this version does not know`() {
        val unknown = PeerMessage.getDefaultInstance()

        assertFailsWith<IllegalArgumentException> { PeerMessageCodec.decode("n1", unknown) }
    }

    @Test
    fun `keeps every field of a list of nodes and tells it from the messages of replicas`() {
        val nodes = listOf(
            ClusterNode("n1", InetSocketAddress.createUnresolved("2001:db8::4", 7_000), instanceId = -1),
            ClusterNode("n2", address = null, instanceId = 0, state = NodeState.REMOVED),
        )
        val message = NodeMessage.Nodes(NodeList(Long.MAX_VALUE, nodes.associateBy { it.id }))
        val encoded = PeerMessage.parseFrom(NodeMessageCodec.encode(message).toByteArray())

        assertEquals(message, NodeMessageCodec.decode(encoded))
        assertEquals(null, NodeMessageCodec.decode(PeerMessageCodec.encode(0, ReplicaMessage.DataExpired(1))))
        assertFailsWith<IllegalArgumentException> { PeerMessageCodec.decode("n1", encoded) }
    }

    @Test
    fun `keeps every field of a report and of its acknowledgment`() {
        val learning = GroupMembers.first(setOf("n1", "n2", "n4"), voting = setOf("n1", "n2"))
        val reports = listOf(
            RangeHolding(KeyRange.CLUSTER, members, learning, membersIndex = 5, leader = "n1", term = 3, sizeBytes = 0),
            RangeHolding(KeyRange(Long.MIN_VALUE, key, end = null), learning, members, membersIndex = 0, leader = null, term = 0),
            RangeHolding(KeyRange(2, Bytes.EMPTY, key), members, members, membersIndex = 9, leader = "n2", term = 1, sizeBytes = 1L shl 40),
        )
        val messages = listOf(
            NodeMessage.Holdings(incarnation = -1, revision = 4, part = 1, parts = 3, full = true, reports),
            NodeMessage.Holdings(incarnation = 1, revision = 5, part = 0, parts = 1, full = false, emptyList(), removed = setOf(-1, 0)),
            NodeMessage.HoldingsAck(incarnation = -1, revision = 4),
        )

        for (message in messages) {
            val encoded = PeerMessage.parseFrom(NodeMessageCodec.encode(message).toByteArray())
            assertEquals(message, NodeMessageCodec.decode(encoded))
            assertFalse(message.isForAnyone, "a stranger could say where the ranges are")
        }
    }

    private fun overTheNetwork(message: ReplicaMessage): ReplicaMessage =
        PeerMessageCodec.decode("n1", PeerMessage.parseFrom(PeerMessageCodec.encode(1, message).toByteArray()))
}
