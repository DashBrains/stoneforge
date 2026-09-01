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

    testImplementation(kotlin("test"))
    testImplementation("ch.qos.logback:logback-classic:1.5.18")
    testImplementation("net.logstash.logback:logstash-logback-encoder:8.1")
}

kotlin {
    jvmToolchain(25)
}

tasks.test {
    useJUnitPlatform()
}
