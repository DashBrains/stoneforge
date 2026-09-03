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
    // Routing owns descriptor lookup and addresses the resolved range replica per
    // ADR 0001's client-API -> routing -> replica flow, so it is the one module
    // between client-api and range-replica that is allowed to depend on both.
    implementation(project(":range-replica"))
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(25)
}

tasks.test {
    useJUnitPlatform()
}
