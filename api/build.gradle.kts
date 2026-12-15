plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    `java-library`
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors = true
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.hikari)
    api(libs.opentelemetry.api)
    api(libs.slf4j.api)

    runtimeOnly(libs.mysql.connector)
    runtimeOnly(libs.logback.classic)

    testFixturesApi(libs.kotlinx.coroutines.core)
    testFixturesApi(libs.opentelemetry.sdk.testing)
    testFixturesApi(libs.testcontainers)
    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.platform.launcher)
    testFixturesApi(libs.kotlin.test.junit5)
    testFixturesRuntimeOnly(libs.mysql.connector)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "512m"
    // Pass the test database through to the forked test JVM
    System.getenv("FBS_TEST_DB_SERVER")?.let { environment("FBS_TEST_DB_SERVER", it) }
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
}
