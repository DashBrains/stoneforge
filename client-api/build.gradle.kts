plugins {
    kotlin("jvm") version "2.3.0"
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":observability"))
    // Deliberately no direct range-replica dependency: ADR 0001 requires business
    // operations to flow client API -> routing -> the addressed range replica, so
    // client-api reaches range-replica only transitively through routing, never
    // directly. See ModuleBoundaryTest for the enforcement proof.
    implementation(project(":routing"))
    testImplementation(kotlin("test"))
    // For EmbeddedDistributedHostTest, which installs a real (in-memory, no exporter)
    // OpenTelemetrySdk instance to prove start() actually installs the host-supplied
    // tracer rather than just storing it.
    testImplementation("io.opentelemetry:opentelemetry-sdk:1.51.0")
}

kotlin {
    jvmToolchain(25)
}

tasks.test {
    useJUnitPlatform()
}
