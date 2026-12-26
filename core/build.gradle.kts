plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.protobuf)
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

dependencies {
    implementation(libs.microraft)
    implementation(libs.opentelemetry.api)
    implementation(libs.protobuf.java)
    implementation(libs.rocksdb)
    implementation(libs.slf4j.api)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit.api)
    testImplementation(libs.opentelemetry.sdk.testing)
    testRuntimeOnly(libs.logback)
}

kotlin {
    jvmToolchain(25)
}

protobuf {
    protoc {
        artifact = libs.protoc.get().toString()
    }
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"

    // Run more simulated histories with -Pstoneforge.simulation.seeds=N, or replay one with
    // -Pstoneforge.simulation.firstSeed=S -Pstoneforge.simulation.seeds=1.
    listOf("stoneforge.simulation.seeds", "stoneforge.simulation.firstSeed").forEach { name ->
        providers.gradleProperty(name).orNull?.let { systemProperty(name, it) }
    }
}
