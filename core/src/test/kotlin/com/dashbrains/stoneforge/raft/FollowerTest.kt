package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import io.microraft.RaftConfig
import io.microraft.executor.RaftNodeExecutor
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.message.RaftMessage
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Makes calls on the follower n1. The test plays the leader n2 and decides what it answers and when. */
internal abstract class FollowerTest {

    @TempDir
    lateinit var directory: Path

    protected val loop = EventLoop()
    protected val sent = mutableListOf<ReplicaMessage.Call>()

    /** The receivers of the messages in the order of sending, whether [awaitRequest] took the message or not. */
    protected val targets = mutableListOf<String>()
    protected val raftMessages = mutableListOf<RaftMessage>()
    protected val database by lazy { NodeDatabase.open(directory) }
    protected val models = DefaultRaftModelFactory()
    protected val key = Bytes.ofUtf8("key")
    protected val value = Bytes.ofUtf8("value")
    protected var isLeaderConnected = true
    protected var leaderStream = PeerStream()

    protected val replica by lazy {
        val executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = loop.after(0, task::run)
            override fun submit(task: Runnable) = loop.after(0, task::run)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
        }
        val transport = ReplicaTransport { target, message ->
            when (message) {
                is ReplicaMessage.Call -> if (isLeaderConnected) {
                    sent += message
                    targets += target
                }
                is ReplicaMessage.Raft -> raftMessages += message.message
                else -> Unit
            }
            leaderStream.takeIf { isLeaderConnected }
        }

        // As in a real node, an election starts while a call still waits.
        val raft = RaftConfig.newBuilder().setLeaderHeartbeatPeriodSecs(1).setLeaderHeartbeatTimeoutSecs(3)
            .setTransferSnapshotsFromFollowersEnabled(false).build()

        Replica.open(ReplicaConfig("n1", setOf("n1", "n2", "n3"), KeyRange.ALL, raft), database, ReplicaRuntime(executor, transport, loop.clock, Random(1)))
    }

    @BeforeTest
    fun follow() {
        replica.start()
        replicate(commitIndex = 0)
    }

    @AfterTest
    fun close() = database.close()

    /** Runs until the node sends its next request to the leader, and takes it from [sent]. */
    protected inline fun <reified T : ReplicaMessage.Call> awaitRequest(): T {
        assertEquals(true, loop.runUntil(1_500) { sent.isNotEmpty() }, "the node sent nothing")

        return assertIs<T>(sent.removeFirst())
    }

    protected fun answer(message: ReplicaMessage.Call) {
        replica.receive("n2", message)
        loop.runFor(10)
    }

    /** Sends what a [leader] sends to keep its lead, with the first [writes] or [operations] of its log. */
    protected fun replicate(commitIndex: Long, writes: Int = 0, leader: String = "n2", term: Int = 1, receiver: Long = 0) =
        replicate(commitIndex, List(writes) { LogOperation.ApplyWrite(Write(listOf(Mutation.Put(key, value)))) }, leader, term, receiver)

    protected fun replicate(commitIndex: Long, operations: List<LogOperation>, leader: String = "n2", term: Int = 1, receiver: Long = 0) {
        val entries = operations.mapIndexed { position, operation ->
            models.createLogEntryBuilder().setIndex(position + 1L).setTerm(1).setOperation(operation).build()
        }
        val message = models.createAppendEntriesRequestBuilder().setGroupId(raftGroupId(1)).setSender(ReplicaId(leader, 0)).setTerm(term)
            .setPreviousLogTerm(if (commitIndex > 0) 1 else 0).setPreviousLogIndex(commitIndex).setCommitIndex(commitIndex).setLogEntries(entries)
            .setQuerySequenceNumber(0).setFlowControlSequenceNumber(0).build()

        replica.receive(leader, ReplicaMessage.Raft(message, receiver))
        loop.runFor(10)
    }
}
