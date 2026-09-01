plugins {
    kotlin("jvm") version "2.3.0"
    application
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":observability"))
    implementation(project(":client-api"))
    implementation(project(":admin-plane"))
    implementation(project(":routing"))
    implementation(project(":range-replica"))
    implementation(project(":consensus-adapter"))
    implementation(project(":storage-engine"))
    implementation(project(":internal-transport"))

    // This is the application edge: observability deliberately exposes only the SLF4J
    // facade to library modules, so the runnable process is what binds a concrete
    // backend, per T0001-06's design.
    runtimeOnly("ch.qos.logback:logback-classic:1.5.18")
    runtimeOnly("net.logstash.logback:logstash-logback-encoder:8.1")

    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(25)
}

application {
    mainClass.set("com.dashbrains.stoneforge.standalone.MainKt")
}

tasks.test {
    useJUnitPlatform()

    // The test JVM itself must run on the same JDK 25 toolchain the classes were
    // compiled for -- otherwise System.getProperty("java.home") (used below to launch
    // the subprocess under test) can point at whatever JDK the Gradle daemon happens
    // to be running on instead, causing an UnsupportedClassVersionError when the
    // subprocess tries to load classes compiled for a newer bytecode version.
    javaLauncher.set(
        javaToolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(25))
        },
    )

    // Process-level tests launch the real classpath as a subprocess rather than
    // calling main() in-process; see StandaloneNodeProcessTest for why.
    systemProperty("stoneforge.test.mainClasspath", sourceSets.main.get().runtimeClasspath.asPath)
    doFirst {
        systemProperty("stoneforge.test.javaHome", javaLauncher.get().metadata.installationPath.asFile.absolutePath)
    }
    dependsOn(tasks.named("jar"))
}
