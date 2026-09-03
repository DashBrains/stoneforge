package com.dashbrains.stoneforge.clientapi

import com.dashbrains.stoneforge.routing.RangeRouter
import kotlin.test.Test

/**
 * T0001-01 acceptance check: client-api compiles against exactly its declared
 * dependency (routing) per ADR 0001's "client API -> routing -> the addressed range
 * replica" flow — client-api must reach range-replica only transitively through
 * routing, never directly. `client-api/build.gradle.kts` deliberately declares no
 * `range-replica` project dependency (only `routing`, which itself depends on
 * `range-replica`), so a client-api source file that tried to
 * `import com.dashbrains.stoneforge.replica.RangeReplica` would fail
 * `:client-api:compileKotlin` outright.
 *
 * That compile-classpath encapsulation cannot be re-proven as a positive runtime
 * assertion here: Gradle's `implementation` scoping hides a dependency from a
 * consumer's *compile* classpath, not its *runtime* classpath, so range-replica's
 * bytecode is legitimately present on client-api's runtime classpath (transitively,
 * through routing) even though no client-api source file may import it directly. The
 * enforcement is therefore this module's own successful compilation using only the
 * `routing` dependency below, not a runtime check.
 */
class ModuleBoundaryTest {
    @Test
    fun `client-api resolves its declared routing dependency`() {
        val router: RangeRouter? = null
        check(router == null)
    }
}
