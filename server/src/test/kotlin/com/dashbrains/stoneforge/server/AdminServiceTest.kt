package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.server.admin.proto.AdminGrpc
import com.dashbrains.stoneforge.server.admin.proto.RemoveNodeRequest
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminServiceTest {

    @Test
    fun `streams progress from different threads in order and ends after success`() {
        val progress = CompletableFuture<(String) -> Unit>()
        val wait = CompletableFuture<Unit>()
        withAdmin({ id, report ->
            assertEquals("old", id)
            report("ranges that still have to give up old or complete their copies: 4")
            progress.complete(report)
            wait
        }) { address ->
            withStub(address) { stub ->
                val messages = stub.removeNode(request)
                assertEquals("ranges that still have to give up old or complete their copies: 4", messages.next().message)

                assertEquals("", messages.next().message, "the server says at once that it has the call")
                progress.get(5, TimeUnit.SECONDS)("ranges that still have to give up old or complete their copies: 2")
                wait.complete(Unit)

                assertEquals("ranges that still have to give up old or complete their copies: 2", messages.next().message)
                assertFalse(messages.hasNext())
            }
        }
    }

    @Test
    fun `reports invalid IDs whether the node throws or fails the future`() {
        val invalid = IllegalArgumentException("use a new ID")
        assertStatus(Status.INVALID_ARGUMENT, "use a new ID") { _, _ -> throw invalid }
        assertStatus(Status.INVALID_ARGUMENT, "use a new ID") { _, _ ->
            CompletableFuture.failedFuture(CompletionException(invalid))
        }
    }

    @Test
    fun `reports a failed removal`() {
        assertStatus(Status.FAILED_PRECONDITION, "could not confirm the last change") { _, _ ->
            CompletableFuture.failedFuture(IllegalStateException("could not confirm the last change"))
        }
    }

    @Test
    fun `reports an unavailable node`() {
        val failure = StoreException.Unavailable()
        assertStatus(Status.UNAVAILABLE, checkNotNull(failure.message)) { _, _ -> CompletableFuture.failedFuture(failure) }
    }

    @Test
    fun `cancels the wait when the operator disconnects`() {
        val wait = CompletableFuture<Unit>()
        val cancelled = CompletableFuture<Boolean>()
        wait.whenComplete { _, _ -> cancelled.complete(wait.isCancelled) }

        withAdmin({ _, report ->
            report("ranges that still have to give up old or complete their copies: 2")
            wait
        }) { address ->
            withStub(address) { stub ->
                val messages = stub.removeNode(request)
                assertEquals("ranges that still have to give up old or complete their copies: 2", messages.next().message)
            }

            assertTrue(cancelled.get(5, TimeUnit.SECONDS))
        }
    }

    private fun assertStatus(status: Status, message: String, remove: RemoveNode) = withAdmin(remove) { address ->
        withStub(address) { stub ->
            val failure = assertFailsWith<StatusRuntimeException> { stub.removeNode(request).hasNext() }

            assertEquals(status.code, failure.status.code)
            assertEquals(message, failure.status.description)
        }
    }

    private val request = RemoveNodeRequest.newBuilder()
        .setNodeId("old")
        .build()
}

internal fun withAdmin(remove: RemoveNode, test: (InetSocketAddress) -> Unit) {
    val address = InetSocketAddress("127.0.0.1", 0)
    val server = serveAdmin(address, remove)

    try {
        test(InetSocketAddress(address.address, server.port))
    } finally {
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)
    }
}

internal fun withStub(address: InetSocketAddress, test: (AdminGrpc.AdminBlockingStub) -> Unit) {
    val channel = NettyChannelBuilder.forAddress(address.hostString, address.port).usePlaintext().build()

    try {
        test(AdminGrpc.newBlockingStub(channel).withDeadlineAfter(10, TimeUnit.SECONDS))
    } finally {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)
    }
}
