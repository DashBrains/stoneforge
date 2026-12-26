package com.dashbrains.stoneforge.experiment

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.network.MAX_MESSAGE_BYTES
import com.dashbrains.stoneforge.network.PeerConnections
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaExecutor
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.raft.ReplicaTransport
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.sun.management.OperatingSystemMXBean
import com.sun.net.httpserver.HttpServer
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.microraft.RaftConfig
import io.microraft.RaftRole
import io.microraft.report.RaftNodeReport.RaftNodeReportReason
import org.rocksdb.Statistics
import org.rocksdb.TickerType
import java.lang.management.ManagementFactory
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.file.Path
import java.time.Clock
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val HOST = "127.0.0.1"
private val marker = Bytes.ofUtf8("recovery-marker")

/** Launch with NODE N THREADS MESSAGES PEER_PORT_BASE CONTROL_PORT_BASE DATA_DIR. */
fun main(args: Array<String>) {
    val number = args[0].toInt()
    val size = args[1].toInt()
    val own = args[2] == "own"
    val grouped = args[3] == "grouped"
    val peerBase = args[4].toInt()
    val controlBase = args[5].toInt()
    val directory = Path.of(args[6])
    val receiveWindow = Integer.getInteger("stoneforge.range.receiveWindow", 256)
    val startBatch = Integer.getInteger("stoneforge.range.startBatch", 0)
    val startStepMs = java.lang.Long.getLong("stoneforge.range.startStepMs", 0)
    val nodeId = "n$number"
    val members = (1..3).associate { "n$it" to InetSocketAddress(HOST, peerBase + it) }

    val os = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
    val memory = ManagementFactory.getMemoryMXBean()
    val threads = ManagementFactory.getThreadMXBean()
    val clock = Clock.systemUTC()
    val leaders = AtomicLongArray(size)
    val changes = AtomicLong()
    val started = AtomicLong()
    val startedAt = AtomicLong()
    val ranges = AtomicReferenceArray<HostedRange>(size)
    val stats = Statistics()
    val database = NodeDatabase.open(directory, stats)
    val wal = RangeWal(database, java.lang.Boolean.getBoolean("stoneforge.range.shareSyncs"))
    val timer = if (!own || grouped) ScheduledThreadPoolExecutor(1) { Thread(it, "range-timer") } else null
    val workers = if (own) null else if (args[2] == "virtual") Executors.newVirtualThreadPerTaskExecutor() else Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors()) { Thread(it, "range-worker") }

    val frames = AtomicLong()
    val bytes = AtomicLong()
    val connections = PeerConnections(nodeId, members, timer.takeIf { grouped }) { sizeBytes ->
        bytes.addAndGet(sizeBytes.toLong())
        frames.incrementAndGet()
    }

    val syncs = ConcurrentLinkedQueue<Pair<Long, Long>>()
    val countSync: (Long, Long) -> Unit = { start, end -> syncs.add(start to end) }
    val raft = RaftConfig.newBuilder()
        .setLeaderHeartbeatPeriodSecs(1)
        .setLeaderHeartbeatTimeoutSecs(3)
        .setLeaderElectionTimeoutMillis(java.lang.Long.getLong("stoneforge.range.electionMs", 500))
        .setCommitCountToTakeSnapshot(Integer.getInteger("stoneforge.range.snapshotEntries", 50_000))
        .setTransferSnapshotsFromFollowersEnabled(false)
        .build()

    fun replica(group: Int): Replica = checkNotNull(ranges.get(group - 1)).replica

    val control = HttpServer.create(InetSocketAddress(HOST, controlBase + number), 0)
    control.executor = Executors.newFixedThreadPool(2)
    control.createContext("/") { request ->
        try {
            val params = request.requestURI.rawQuery.orEmpty()
            val result = when (request.requestURI.path) {
                "/status" -> listOf(
                    System.nanoTime(), os.processCpuTime, frames.get(), bytes.get(), changes.get(),
                    memory.heapMemoryUsage.used, memory.heapMemoryUsage.max, threads.threadCount,
                    stats.getTickerCount(TickerType.WAL_FILE_SYNCED), started.get(), startedAt.get(),
                    wal.syncNanos.get() / 1000,
                ).joinToString(" ")
                "/cpu" -> "${System.nanoTime()} ${os.processCpuTime}"
                "/groups" -> (0 until size).joinToString("\n") { i ->
                    val range = ranges.get(i)
                    "${leaders.get(i)} ${range?.replica?.appliedIndex ?: 0} ${range?.replica?.isRunning ?: true}"
                }
                "/sync" -> syncs.joinToString("\n") { (from, to) -> "$from $to" }
                "/mark" -> {
                    val groups = params.split(',').map(String::toInt)
                    groups.chunked(64).forEach { chunk ->
                        val pending = chunk.map { group -> replica(group).put(marker, markerValue(group)) }
                        await(pending)
                        check(pending.all { it.join() == WriteResult.Applied })
                    }
                    groups.size.toString()
                }
                "/verify" -> {
                    val consistency = if (params == "strong") Consistency.STRONG else Consistency.EVENTUAL
                    (1..size).chunked(64).forEach { chunk ->
                        val pending = chunk.map { group -> replica(group).get(marker, consistency) }
                        await(pending)
                        pending.forEachIndexed { index, read ->
                            check(read.join() == markerValue(chunk[index])) { "missing marker for range ${chunk[index]}" }
                        }
                    }
                    clock.millis().toString()
                }
                "/load" -> busyRange(replica(1))
                else -> error("unknown request")
            }
            val response = result.encodeToByteArray()
            request.sendResponseHeaders(200, response.size.toLong())
            request.responseBody.use { it.write(response) }
        } catch (failure: Exception) {
            val response = failure.toString().encodeToByteArray()
            request.sendResponseHeaders(500, response.size.toLong())
            request.responseBody.use { it.write(response) }
        } finally {
            request.close()
        }
    }
    control.start()

    NettyServerBuilder.forAddress(members.getValue(nodeId))
        .addService(RangePeerService(nodeId, members.keys, ranges, receiveWindow))
        .maxInboundMessageSize(MAX_MESSAGE_BYTES)
        .permitKeepAliveTime(1, TimeUnit.SECONDS)
        .build().start()

    for (group in 1..size) {
        val index = group - 1
        val executor = if (own) ReplicaExecutor("$nodeId-r$group") else RangeExecutor(checkNotNull(workers), checkNotNull(timer))
        val config = ReplicaConfig(nodeId, members.keys, raft, groupId = group)
        val transport = ReplicaTransport { address, message -> connections.send(address, message, group) }
        val runtime = ReplicaRuntime(executor, transport, clock, Random(), report = { report ->
            if (report.reason == RaftNodeReportReason.ROLE_CHANGE) {
                val before = leaders.get(index)
                val after = if (report.role == RaftRole.LEADER) {
                    if (before == 0L) clock.millis() else before
                } else 0L
                if (before != after) {
                    leaders.set(index, after)
                    changes.incrementAndGet()
                }
            }
        })
        val prefix = ByteBuffer.allocate(Int.SIZE_BYTES).putInt(group).array()
        val replica = Replica.open(config, database, runtime, prefix, countSync, wal::sync)
        replica.stopped.thenRun { errorAndHalt("range $group stopped", null) }
        replica.start().whenComplete { _, failure ->
            if (failure != null) errorAndHalt("range $group could not start", failure)
            if (started.incrementAndGet() == size.toLong()) startedAt.set(clock.millis())
        }
        ranges.set(index, HostedRange(replica, executor))
        if (startBatch > 0 && group % startBatch == 0 && group < size) Thread.sleep(startStepMs)
    }
}

private fun markerValue(group: Int): Bytes = Bytes.ofUtf8("group-$group")

private fun await(futures: List<CompletableFuture<*>>) {
    CompletableFuture.allOf(*futures.toTypedArray()).get(12, TimeUnit.SECONDS)
}

private fun errorAndHalt(message: String, failure: Throwable?) {
    System.err.println(message)
    failure?.printStackTrace()
    Runtime.getRuntime().halt(2)
}

/** A ticket is issued after the caller's write. A flush covers tickets already issued when it begins. */
private class RangeWal(private val database: NodeDatabase, private val shareSyncs: Boolean) {
    private val issued = AtomicLong()
    private val lock = ReentrantLock()
    private val flushed = lock.newCondition()
    private var durable = 0L
    private var isFlushing = false
    val syncNanos = AtomicLong()

    fun sync() {
        if (!shareSyncs) {
            flush()
            return
        }

        val ticket = issued.incrementAndGet()
        lock.withLock {
            while (ticket > durable) {
                if (isFlushing) {
                    flushed.await()
                    continue
                }

                isFlushing = true
                val through = issued.get()
                lock.unlock()
                try {
                    flush()
                } finally {
                    lock.lock()
                }
                durable = through
                isFlushing = false
                flushed.signalAll()
            }
        }
    }

    private fun flush() {
        val before = System.nanoTime()
        database.sync()
        syncNanos.addAndGet(System.nanoTime() - before)
    }
}
