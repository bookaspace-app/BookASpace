plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors = true
        // The hand-written data layer is @Deprecated until the last use of it is gone: a warning, not an error
        freeCompilerArgs.add("-Xwarning-level=DEPRECATION:warning")
    }
}

dependencies {
    implementation(project(":api"))
    implementation(libs.clikt)
    runtimeOnly(libs.mysql.connector)
    runtimeOnly(libs.logback.classic)
}

application {
    applicationName = "bookaspace-import"
    mainClass.set("app.bookaspace.importer.MainKt")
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
    // The tests run on the TiDB that BOOKASPACE_TEST_DB_URL names (a JDBC URL without a database), or on one they start in Docker. A different server is a different run.
    inputs.property("bookaspaceTestDbUrl", providers.environmentVariable("BOOKASPACE_TEST_DB_URL").orElse(""))
    inputs.property("bookaspaceTestDbUser", providers.environmentVariable("BOOKASPACE_TEST_DB_USER").orElse(""))
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
}
