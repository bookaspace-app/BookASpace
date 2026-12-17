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
    mainClass.set("app.bookaspace.migrator.MainKt")
}

dependencies {
    testImplementation(testFixtures(project(":api")))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test.junit5)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// `./gradlew :migrator:run --args="diff"` is the migrator for local development, on the database of `docker compose up tidb` unless ConnectionStrings__db says
// otherwise. A non-zero exit code of the command shows as a failed build whatever it was: `diff` says 2 only from the installed one (`installDist`, `bin/migrator`).
tasks.named<JavaExec>("run") {
    environment("ConnectionStrings__db", System.getenv("ConnectionStrings__db") ?: "Server=127.0.0.1;Port=4000;User ID=root;Database=bookaspace")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "512m"
    // The tests run on the TiDB that BOOKASPACE_TEST_DB_SERVER names, or on one they start in Docker. A different server is a different run.
    inputs.property("bookaspaceTestDbServer", providers.environmentVariable("BOOKASPACE_TEST_DB_SERVER").orElse(""))
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
}
