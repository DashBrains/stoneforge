plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
rootProject.name = "stoneforge"

include(
    "observability",
    "client-api",
    "routing",
    "range-replica",
    "consensus-adapter",
    "storage-engine",
    "internal-transport",
    "admin-plane",
    "standalone-node",
)