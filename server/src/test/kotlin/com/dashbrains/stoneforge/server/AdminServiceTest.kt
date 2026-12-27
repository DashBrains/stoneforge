package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.server.admin.proto.AdminGrpc
import com.dashbrains.stoneforge.server.admin.proto.ReplaceNodeRequest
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
        val replacement = CompletableFuture<Unit>()
        withAdmin({ dead, new, address, report ->
            assertEquals("old", dead)
            assertEquals("new", new)
            assertEquals(InetSocketAddress.createUnresolved("replacement", 9000), address)
            report("Adding the new node.")
            progress.complete(report)
            replacement
        }) { address ->
            withStub(address) { stub ->
                val messages = stub.replaceNode(request)
                assertEquals("Adding the new node.", messages.next().message)

                assertEquals("", messages.next().message, "the server says at once that it has the call")
                progress.get(5, TimeUnit.SECONDS)("Waiting for the new node to catch up.")
                replacement.complete(Unit)

                assertEquals("Waiting for the new node to catch up.", messages.next().message)
                assertFalse(messages.hasNext())
            }
        }
    }

    @Test
    fun `rejects an invalid address before calling the node`() {
        withAdmin({ _, _, _, _ -> error("unexpected replacement") }) { address ->
            withStub(address) { stub ->
                val invalid = request.toBuilder().setNewAddress("replacement").build()
                val failure = assertFailsWith<StatusRuntimeException> { stub.replaceNode(invalid).hasNext() }

                assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
                assertEquals("new address needs host:port, got 'replacement'", failure.status.description)
            }
        }
    }

    @Test
    fun `reports invalid IDs whether the node throws or fails the future`() {
        val invalid = IllegalArgumentException("use a new ID")
        assertStatus(Status.INVALID_ARGUMENT, "use a new ID") { _, _, _, _ -> throw invalid }
        assertStatus(Status.INVALID_ARGUMENT, "use a new ID") { _, _, _, _ ->
            CompletableFuture.failedFuture(CompletionException(invalid))
        }
    }

    @Test
    fun `reports a refused replacement`() {
        assertStatus(Status.FAILED_PRECONDITION, "both nodes already vote") { _, _, _, _ ->
            CompletableFuture.failedFuture(IllegalStateException("both nodes already vote"))
        }
    }

    @Test
    fun `reports an unavailable node`() {
        val failure = StoreException.Unavailable()
        assertStatus(Status.UNAVAILABLE, checkNotNull(failure.message)) { _, _, _, _ -> CompletableFuture.failedFuture(failure) }
    }

    @Test
    fun `cancels the replacement when the operator disconnects`() {
        val replacement = CompletableFuture<Unit>()
        val cancelled = CompletableFuture<Boolean>()
        replacement.whenComplete { _, _ -> cancelled.complete(replacement.isCancelled) }

        withAdmin({ _, _, _, report ->
            report("Waiting for the new node to catch up.")
            replacement
        }) { address ->
            withStub(address) { stub ->
                val messages = stub.replaceNode(request)
                assertEquals("Waiting for the new node to catch up.", messages.next().message)
            }

            assertTrue(cancelled.get(5, TimeUnit.SECONDS))
        }
    }

    private fun assertStatus(status: Status, message: String, replace: ReplaceNode) = withAdmin(replace) { address ->
        withStub(address) { stub ->
            val failure = assertFailsWith<StatusRuntimeException> { stub.replaceNode(request).hasNext() }

            assertEquals(status.code, failure.status.code)
            assertEquals(message, failure.status.description)
        }
    }

    private val request = ReplaceNodeRequest.newBuilder()
        .setDeadNodeId("old")
        .setNewNodeId("new")
        .setNewAddress("replacement:9000")
        .build()
}

internal fun withAdmin(replace: ReplaceNode, test: (InetSocketAddress) -> Unit) {
    val address = InetSocketAddress("127.0.0.1", 0)
    val server = serveAdmin(address, replace)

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
