plugins {
    application
    alias(libs.plugins.kotlin.jvm)
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

dependencies {
    implementation(project(":core"))
    implementation(libs.slf4j.api)
    runtimeOnly(libs.logback)
    runtimeOnly(libs.logstash.encoder)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit.api)
}

kotlin {
    jvmToolchain(25)
}

application {
    mainClass.set("com.dashbrains.stoneforge.server.MainKt")
}

tasks.test {
    useJUnitPlatform()

    // The tests launch the server as a separate process, on the JDK the classes were compiled for.
    systemProperty("stoneforge.test.mainClasspath", sourceSets.main.get().runtimeClasspath.asPath)
    doFirst {
        systemProperty("stoneforge.test.javaHome", javaLauncher.get().metadata.installationPath.asFile.absolutePath)
    }
}
