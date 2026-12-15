plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors = true
    }
}

dependencies {
    implementation(project(":api"))
    runtimeOnly(libs.mysql.connector)
    runtimeOnly(libs.logback.classic)
}

application {
    mainClass.set("app.bookaspace.fbs.migrator.MainKt")
}

dependencies {
    testImplementation(testFixtures(project(":api")))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test.junit5)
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
