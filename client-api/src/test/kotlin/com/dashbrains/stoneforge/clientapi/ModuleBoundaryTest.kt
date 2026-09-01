package com.dashbrains.stoneforge.clientapi

import com.dashbrains.stoneforge.replica.RangeReplica
import com.dashbrains.stoneforge.routing.RangeRouter
import kotlin.test.Test

/**
 * T0001-01 acceptance check: client-api compiles against exactly its declared
 * dependencies (routing, range-replica) per ADR 0001's client-API-to-routing-to-replica
 * flow. This is a compile-time boundary proof, not a behavioral test — there is no
 * business logic yet to exercise.
 */
class ModuleBoundaryTest {
    @Test
    fun `client-api resolves its declared module dependencies`() {
        val router: RangeRouter? = null
        val replica: RangeReplica? = null
        check(router == null && replica == null)
    }
}
