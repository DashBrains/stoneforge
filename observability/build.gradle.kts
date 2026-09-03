plugins {
    kotlin("jvm") version "2.3.0"
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    // Facade only. Consumers get SLF4J transitively; the concrete backend (Logback)
    // is deliberately not exposed here so no module is forced onto a specific
    // implementation before there's a real running process (T0001-02) to configure one.
    api("org.slf4j:slf4j-api:2.0.17")

    // Tracing facade, same pattern as SLF4J: the API type (Tracer/Span) is exposed to
    // every consumer, but Tracing.openTelemetry defaults to OpenTelemetry.noop() until
    // an application edge installs a real SDK -- no module is forced onto a specific
    // tracing backend/exporter before one exists to configure.
    api("io.opentelemetry:opentelemetry-api:1.51.0")

    testImplementation(kotlin("test"))
    testImplementation("ch.qos.logback:logback-classic:1.5.18")
    testImplementation("net.logstash.logback:logstash-logback-encoder:8.1")
    testImplementation("io.opentelemetry:opentelemetry-sdk:1.51.0")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing:1.51.0")
}

kotlin {
    jvmToolchain(25)
}

tasks.test {
    useJUnitPlatform()
}
