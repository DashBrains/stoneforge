plugins {
    application
    alias(libs.plugins.kotlin.jvm)
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

dependencies {
    implementation(project(":client"))
    runtimeOnly(libs.logback)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit.api)
}

kotlin {
    jvmToolchain(25)
}

application {
    mainClass.set("com.dashbrains.stoneforge.benchmark.MainKt")
    // The client loads the shared types of core, which load RocksDB and Netty.
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    useJUnitPlatform()
}
