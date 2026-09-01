package com.dashbrains.stoneforge.observability

import org.slf4j.MDC

/**
 * Correlation-context keys carried by every structured log line where applicable, and
 * the scoped helper that sets/restores them. Field names match the identifiers already
 * used throughout the architecture and API documents (request/operation identity,
 * range/replica identity, Raft position) so log correlation lines up with the
 * request/response headers and audit records those documents already require.
 *
 * Only pass identifiers through [withContext] — never a key, value, credential, or
 * certificate. Wrap anything that must never reach a log line in [Redacted] instead.
 */
object LogContext {
    const val REQUEST_ID = "requestId"
    const val OPERATION_ID = "operationId"
    const val NODE_ID = "nodeId"
    const val CLUSTER_ID = "clusterId"
    const val RESTORE_EPOCH = "restoreEpoch"
    const val RANGE_ID = "rangeId"
    const val DESCRIPTOR_GENERATION = "descriptorGeneration"
    const val ROUTING_EPOCH = "routingEpoch"
    const val REPLICA_ID = "replicaId"
    const val RAFT_TERM = "raftTerm"
    const val APPLIED_INDEX = "appliedIndex"

    /**
     * Runs [block] with the given correlation fields present in the logging MDC,
     * restoring whatever was there before (per key) afterward, including on exception.
     */
    inline fun <T> withContext(vararg fields: Pair<String, String>, block: () -> T): T {
        val previous = fields.map { (key, _) -> key to MDC.get(key) }
        fields.forEach { (key, value) -> MDC.put(key, value) }
        try {
            return block()
        } finally {
            previous.forEach { (key, value) ->
                if (value == null) MDC.remove(key) else MDC.put(key, value)
            }
        }
    }
}

/**
 * Wraps a value that must never appear in a log line, error message, or trace
 * attribute — request values, keys, credentials, tokens, and certificate material.
 * [toString] always returns a fixed placeholder regardless of the wrapped value, so an
 * accidental `logger.info("$secret")` cannot leak it.
 */
@JvmInline
value class Redacted<T>(val value: T) {
    override fun toString(): String = "[redacted]"
}
