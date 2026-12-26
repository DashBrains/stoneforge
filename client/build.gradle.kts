plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.protobuf)
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

dependencies {
    api(project(":core"))
    api(libs.grpc.protobuf)
    api(libs.grpc.stub)
    api(libs.protobuf.java)
    implementation(libs.grpc.netty)

    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":core")))
    testImplementation(libs.junit.api)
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
}
