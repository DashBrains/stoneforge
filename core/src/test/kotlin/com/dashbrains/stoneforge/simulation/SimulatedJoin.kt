package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.network.JoinAnswer
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeDatabase
import java.util.concurrent.ExecutionException

/** Takes a new node through the steps that a real one takes when it joins. It runs the cluster meanwhile. */
internal class SimulatedJoin(private val cluster: SimulatedCluster, private val id: String, private val powerFails: Boolean = false) {

    /** Runs before each request to a member, and after each answer. */
    var onRequest: () -> Unit = ::failAtTimes
    var onAnswer: () -> Unit = ::failAtTimes

    /** Returns once the node has stored that it belongs to the cluster. */
    fun run() {
        while (true) if (attempt()) return
    }

    /** Returns `false` if the power failed. */
    fun attempt(): Boolean {
        val options = cluster.optionsOf(id)
        val database = NodeDatabase.open(options.dataDirectory)

        try {
            options.claimIdentity(database) { own, _ -> ask(own) }
        } catch (failure: PowerFailure) {
            cluster.cutPower(id, database)
            return false
        } catch (failure: Throwable) {
            database.close()
            throw failure
        }

        // Everything the node needs to start has to be on the disk now.
        if (powerFails) cluster.cutPower(id, database) else database.close()
        return true
    }

    private fun ask(own: ClusterNode): JoinAnswer {
        repeat(200) {
            val members = cluster.runningNodes.filter { it.started.isDone && !it.membership.isExcluded }
            if (members.isNotEmpty()) {
                val member = members[cluster.random.nextInt(members.size)]
                onRequest()
                val answer = cluster.network.askToStore(from = null, member.id, own)
                cluster.loop.runUntil(20_000, answer::isDone)
                onAnswer()

                try {
                    val (identity, directory) = member.membership.let { it.identity to it.directory }
                    val met = directory.metFounders(answer.get())

                    return JoinAnswer.of(JoinAnswer(directory.founderAddresses(), identity.splitKeys, identity.copies, answer.get(), met).toResponse())
                } catch (failure: ExecutionException) {
                    if (failure.cause !is StoreException) throw failure.cause ?: failure
                }
            }
            cluster.loop.runFor(100)
        }

        error("$id could not join in 200 attempts")
    }

    private fun failAtTimes() {
        if (powerFails && cluster.random.nextInt(4) == 0) throw PowerFailure()
    }

    class PowerFailure : RuntimeException()
}
