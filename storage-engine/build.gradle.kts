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
    testImplementation(kotlin("test"))
    // ByteKeyOrderingTest proves our comparator matches RocksDB's actual default
    // bytewise comparator against a real engine, not just our own re-implementation.
    testImplementation("org.rocksdb:rocksdbjni:10.2.1")
}

kotlin {
    jvmToolchain(25)
}

tasks.test {
    useJUnitPlatform()
}
