plugins {
    `java-library`
    `java-test-fixtures`
}

group = "com.dashbrains"
version = "1.0-SNAPSHOT"

dependencies {
    implementation(libs.slf4j.api)
    compileOnly(libs.findbugs.annotations)

    testFixturesImplementation(libs.assertj)
    testFixturesImplementation(libs.junit4)
    testFixturesImplementation(libs.slf4j.api)
    testFixturesCompileOnly(libs.findbugs.annotations)

    testImplementation(libs.assertj)
    testImplementation(libs.junit4)
    testImplementation(libs.mockito)
    testCompileOnly(libs.findbugs.annotations)
    testRuntimeOnly(libs.logback)
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.withType<JavaCompile>().configureEach {
    // MicroRaft is written for Java 11. A newer compiler setting rejects some of its code.
    options.release = 11
}

tasks.test {
    useJUnit()
    // The tests wait for real timers most of the time.
    maxParallelForks = 4
}

tasks.jar {
    from("LICENSE", "NOTICE") {
        into("META-INF")
    }
}
