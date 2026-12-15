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
    testImplementation(libs.junit.jupiter.params)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "512m"
    // The tests run on the TiDB that FBS_TEST_DB_SERVER names, or on one they start in Docker. A different server is a different run.
    inputs.property("fbsTestDbServer", providers.environmentVariable("FBS_TEST_DB_SERVER").orElse(""))
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
}
