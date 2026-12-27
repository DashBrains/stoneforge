plugins {
    application
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.protobuf)
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

dependencies {
    implementation(project(":client"))
    implementation(project(":core"))
    implementation(libs.grpc.netty)
    implementation(libs.grpc.protobuf)
    implementation(libs.grpc.stub)
    implementation(libs.protobuf.java)
    implementation(libs.slf4j.api)
    runtimeOnly(libs.logback)

    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":core")))
    testImplementation(libs.junit.api)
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

application {
    mainClass.set("com.dashbrains.stoneforge.server.MainKt")
    // RocksDB and Netty load native libraries.
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"

    // The tests launch the server as a separate process, on the JDK the classes were compiled for.
    systemProperty("stoneforge.test.mainClasspath", sourceSets.main.get().runtimeClasspath.asPath)
    doFirst {
        systemProperty("stoneforge.test.javaHome", javaLauncher.get().metadata.installationPath.asFile.absolutePath)
    }
}
