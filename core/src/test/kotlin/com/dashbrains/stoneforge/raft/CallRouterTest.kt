package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.NodeDatabase
import io.microraft.RaftConfig
import io.microraft.executor.RaftNodeExecutor
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.message.PreVoteRequest
import io.microraft.model.message.RaftMessage
import io.microraft.model.message.VoteRequest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Makes calls on the follower n1. The test plays the leader n2 and decides what it answers and when. */
class CallRouterTest {

    @TempDir
    lateinit var directory: Path

    private val loop = EventLoop()
    private val sent = mutableListOf<ReplicaMessage.Call>()
    private val raftMessages = mutableListOf<RaftMessage>()
    private val database by lazy { NodeDatabase.open(directory) }
    private val models = DefaultRaftModelFactory()
    private val key = Bytes.ofUtf8("key")
    private val value = Bytes.ofUtf8("value")
    private var isLeaderConnected = true

    private val replica by lazy {
        val executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = loop.after(0, task::run)
            override fun submit(task: Runnable) = loop.after(0, task::run)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
        }
        val transport = ReplicaTransport { _, message ->
            when (message) {
                is ReplicaMessage.Call -> if (isLeaderConnected) sent += message
                is ReplicaMessage.Raft -> raftMessages += message.message
                else -> Unit
            }
            isLeaderConnected
        }

        // As in a real node, an election starts while a call still waits.
        val raft = RaftConfig.newBuilder().setLeaderHeartbeatPeriodSecs(1).setLeaderHeartbeatTimeoutSecs(3)
            .setTransferSnapshotsFromFollowersEnabled(false).build()

        Replica.open(ReplicaConfig("n1", setOf("n1", "n2", "n3"), raft), database, ReplicaRuntime(executor, transport, loop.clock, Random(1)))
    }

    @BeforeTest
    fun follow() {
        replica.start()
        replicate(commitIndex = 0)
    }

    @AfterTest
    fun close() = database.close()

    @Test
    fun `sends a write again only after an answer to the last attempt`() {
        val call = replica.put(key, value)
        val first = awaitRequest<ReplicaMessage.WriteRequest>()

        answer(ReplicaMessage.CallFailed(first.callId, hadNoEffect = true))
        val second = awaitRequest<ReplicaMessage.WriteRequest>()
        assertEquals(first.write, second.write)

        // The network can repeat an answer. The second write may be in the log of the leader by now.
        answer(ReplicaMessage.CallFailed(first.callId, hadNoEffect = true))
        loop.runFor(1_000)
        assertEquals(emptyList(), sent)

        answer(ReplicaMessage.WriteAnswer(second.callId, WriteResult.Applied))
        assertEquals(WriteResult.Applied, call.getNow(null))
    }

    /** The follower that was refused takes over and has the write in its own log when the refusal arrives again. */
    @Test
    fun `a new leader logs a write once although an old refusal is repeated`() {
        val call = replica.put(key, value)
        val refusal = ReplicaMessage.CallFailed(awaitRequest<ReplicaMessage.WriteRequest>().callId, hadNoEffect = true)
        answer(refusal)
        // Every other attempt fails as well until the test elects this node.
        isLeaderConnected = false
        elect()
        assertEquals(true, loop.runUntil(1_000) { loggedWrites().isNotEmpty() }, "the new leader did not log the write")

        answer(refusal)
        loop.runFor(500)
        assertEquals(1, loggedWrites().size)
        replica.stop()
        loop.runFor(10)

        assertIs<StoreException.OutcomeUnknown>(failureOf(call))
    }

    @Test
    fun `never sends a write again that may take effect`() {
        val unanswered = replica.put(key, value)
        awaitRequest<ReplicaMessage.WriteRequest>()
        val failed = replica.put(key, value)
        answer(ReplicaMessage.CallFailed(awaitRequest<ReplicaMessage.WriteRequest>().callId, hadNoEffect = false))

        assertIs<StoreException.OutcomeUnknown>(failureOf(failed))
        repeat(8) {
            assertEquals(false, unanswered.isDone)
            replicate(commitIndex = 0)
            loop.runFor(1_000)
        }

        assertIs<StoreException.OutcomeUnknown>(failureOf(unanswered))
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `a write that was never sent had no effect`() {
        isLeaderConnected = false
        val call = replica.put(key, value)
        loop.runFor(2_000)
        assertEquals(false, call.isDone)

        isLeaderConnected = true
        replicate(commitIndex = 0)
        answer(ReplicaMessage.WriteAnswer(awaitRequest<ReplicaMessage.WriteRequest>().callId, WriteResult.ConditionFailed(key)))
        assertEquals(WriteResult.ConditionFailed(key), call.getNow(null))

        isLeaderConnected = false
        val second = replica.put(key, value)
        loop.runFor(8_100)
        assertIs<StoreException.Unavailable>(failureOf(second))
    }

    @Test
    fun `a strong read waits until the node has applied what the leader names`() {
        val call = replica.get(key)
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 1))

        replicate(commitIndex = 0, writes = 1)
        loop.runFor(500)
        assertEquals(false, call.isDone)

        replicate(commitIndex = 1)
        loop.runFor(200)
        assertEquals(value, call.getNow(null))
    }

    @Test
    fun `a best-effort read sees new data if the node catches up in time`() {
        val call = replica.get(key, Consistency.BEST_EFFORT)
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 1))
        loop.runFor(500)
        assertEquals(false, call.isDone)

        replicate(commitIndex = 0, writes = 1)
        replicate(commitIndex = 1)
        loop.runFor(200)

        assertEquals(value, call.getNow(null))
    }

    @Test
    fun `a read that knows its index asks no more, whatever arrives again`() {
        val call = replica.get(key)
        val id = awaitRequest<ReplicaMessage.ReadIndexRequest>().callId
        answer(ReplicaMessage.ReadIndex(id, index = 1))

        answer(ReplicaMessage.CallFailed(id, hadNoEffect = true))
        loop.runFor(2_500)

        assertEquals(emptyList(), sent)
        assertEquals(false, call.isDone)
    }

    @Test
    fun `a strong read asks again when no answer arrives`() {
        val call = replica.get(key)
        awaitRequest<ReplicaMessage.ReadIndexRequest>()

        val repeated = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        answer(ReplicaMessage.ReadIndex(repeated.callId, index = 0))

        assertEquals(true, call.isDone)
        assertEquals(null, call.getNow(value))
    }

    @Test
    fun `reads differ in what they do when the leader does not answer`() {
        val eventual = replica.get(key, Consistency.EVENTUAL)
        val bestEffort = replica.get(key, Consistency.BEST_EFFORT)
        val strong = replica.get(key)

        loop.runFor(0)
        assertEquals(listOf(true, false, false), listOf(eventual, bestEffort, strong).map { it.isDone })
        loop.runFor(1_100)
        assertEquals(listOf(null, null), listOf(eventual, bestEffort).map { it.getNow(value) })
        assertEquals(false, strong.isDone)
        loop.runFor(7_000)
        assertIs<StoreException.Unavailable>(failureOf(strong))
    }

    @Test
    fun `a best-effort read does not wait for a leader that refuses`() {
        val call = replica.get(key, Consistency.BEST_EFFORT)

        answer(ReplicaMessage.CallFailed(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, hadNoEffect = true))

        assertEquals(true, call.isDone)
    }

    @Test
    fun `a node that does not lead refuses the calls of others`() {
        replica.receive("n3", ReplicaMessage.WriteRequest(1, Write(listOf(Mutation.Delete(key)))))
        replica.receive("n3", ReplicaMessage.ReadIndexRequest(2))
        loop.runFor(10)

        assertEquals(setOf<ReplicaMessage>(ReplicaMessage.CallFailed(1, hadNoEffect = true), ReplicaMessage.CallFailed(2, hadNoEffect = true)), sent.toSet())
    }

    @Test
    fun `a node that stops ends the calls that wait`() {
        val write = replica.put(key, value)
        val read = replica.get(key)
        loop.runFor(10)
        replica.stop()
        loop.runFor(10)

        assertIs<StoreException.OutcomeUnknown>(failureOf(write))
        assertIs<StoreException.Unavailable>(failureOf(read))
    }

    /** Runs until the node sends its next request to the leader, and takes it from [sent]. */
    private inline fun <reified T : ReplicaMessage.Call> awaitRequest(): T {
        assertEquals(true, loop.runUntil(1_500) { sent.isNotEmpty() }, "the node sent nothing")

        return assertIs<T>(sent.removeFirst())
    }

    private fun answer(message: ReplicaMessage.Call) {
        replica.receive("n2", message)
        loop.runFor(10)
    }

    /** Sends what the leader n2 sends to keep its lead, with the first [writes] entries of its log. */
    private fun replicate(commitIndex: Long, writes: Int = 0) {
        val entries = (1L..writes).map { index ->
            val operation = LogOperation.ApplyWrite(Write(listOf(Mutation.Put(key, value))))
            models.createLogEntryBuilder().setIndex(index).setTerm(1).setOperation(operation).build()
        }
        val message = models.createAppendEntriesRequestBuilder().setGroupId(GROUP_ID).setSender(NodeId("n2")).setTerm(1)
            .setPreviousLogTerm(if (commitIndex > 0) 1 else 0).setPreviousLogIndex(commitIndex).setCommitIndex(commitIndex).setLogEntries(entries)
            .setQuerySequenceNumber(0).setFlowControlSequenceNumber(0).build()

        replica.receive("n2", ReplicaMessage.Raft(message))
        loop.runFor(10)
    }

    /** Lets the node win the next election with the votes of n3. */
    private fun elect() {
        val builders = { term: Int, isPreVote: Boolean ->
            if (isPreVote) {
                models.createPreVoteResponseBuilder().setGroupId(GROUP_ID).setSender(NodeId("n3")).setTerm(term).setGranted(true).build()
            } else {
                models.createVoteResponseBuilder().setGroupId(GROUP_ID).setSender(NodeId("n3")).setTerm(term).setGranted(true).build()
            }
        }
        raftMessages.clear()
        assertEquals(true, loop.runUntil(10_000) { raftMessages.any { it is PreVoteRequest } }, "the node started no election")
        replica.receive("n3", ReplicaMessage.Raft(builders(raftMessages.last { it is PreVoteRequest }.term, true)))
        assertEquals(true, loop.runUntil(1_000) { raftMessages.any { it is VoteRequest } }, "the node asked for no vote")
        replica.receive("n3", ReplicaMessage.Raft(builders(raftMessages.last { it is VoteRequest }.term, false)))
    }

    private fun loggedWrites(): List<Long> = checkNotNull(RocksRaftStore(database).restore()).logEntries
        .filter { it.operation is LogOperation.ApplyWrite }.map { it.index }

    private fun failureOf(call: CompletableFuture<*>): Throwable? = call.handle { _, failure -> failure }.getNow(null)
}
