plugins {
    `java-library`
    `java-test-fixtures`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.protobuf)
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

dependencies {
    implementation(libs.grpc.netty)
    implementation(libs.grpc.protobuf)
    implementation(libs.grpc.stub)
    implementation(libs.microraft)
    implementation(libs.opentelemetry.api)
    implementation(libs.protobuf.java)
    implementation(libs.rocksdb)
    implementation(libs.slf4j.api)

    testFixturesImplementation(kotlin("test"))
    testFixturesImplementation(libs.junit.api)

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
    plugins {
        create("grpc") {
            artifact = libs.grpc.protoc.get().toString()
        }
    }
    generateProtoTasks {
        ofSourceSet("main").forEach { task ->
            task.plugins {
                create("grpc")
            }
        }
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

// Scratch harness. The Python driver starts three independent JVMs on this classpath.
tasks.register("rangeExperimentClasspath") {
    dependsOn(tasks.testClasses)
    doLast {
        layout.buildDirectory.file("range-experiment-classpath").get().asFile
            .writeText(sourceSets.test.get().runtimeClasspath.asPath)
    }
}
