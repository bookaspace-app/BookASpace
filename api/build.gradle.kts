plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    `java-library`
    application
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors = true
        freeCompilerArgs.add("-Xjsr305=strict")
        // The hand-written layers that are being replaced are @Deprecated; until the last use of them is gone they are warnings and not errors
        freeCompilerArgs.add("-Xwarning-level=DEPRECATION:warning")
    }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.hikari)
    api(libs.opentelemetry.api)
    api(libs.slf4j.api)
    api(libs.ktor.server.core)
    api(libs.ktor.server.netty)
    api(libs.ktor.server.config.yaml)
    api(libs.ktor.client.core)
    api(libs.ktor.client.cio)
    api(libs.ktor.client.content.negotiation)
    // Platform slice: CORS, compression, forwarded headers, OTLP export
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.compression)
    implementation(libs.ktor.server.forwarded.header)
    api(libs.ktor.server.auth)
    api(libs.ktor.server.auth.jwt)
    api(libs.ktor.server.sessions)
    api(libs.ktor.server.content.negotiation)
    api(libs.ktor.serialization.kotlinx.json)
    api(libs.ktor.server.status.pages)
    api(libs.ktor.server.request.validation)
    api(libs.ktor.server.rate.limit)
    api(libs.ktor.server.call.id)
    api(libs.java.jwt)
    api(libs.jwks.rsa)
    api(libs.exposed.core)
    api(libs.exposed.java.time)
    api(libs.exposed.json)
    api(libs.flyway.core)
    runtimeOnly(libs.flyway.mysql)
    api(libs.exposed.jdbc)
    api(libs.exposed.migration.core)
    api(libs.exposed.migration.jdbc)
    implementation(libs.opentelemetry.ktor)
    implementation(libs.opentelemetry.autoconfigure)
    api(libs.opentelemetry.sdk)
    implementation(libs.opentelemetry.exporter.otlp)
    // SCrypt for the phone number sign-in (LegacyAuth slice)
    api(libs.bouncycastle.bcprov)

    runtimeOnly(libs.mysql.connector)
    runtimeOnly(libs.logback.classic)

    testFixturesApi(libs.kotlinx.coroutines.core)
    testFixturesApi(libs.ktor.client.core)
    testFixturesApi(libs.ktor.client.cio)
    testFixturesApi(libs.ktor.client.mock)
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

application {
    mainClass.set("app.bookaspace.MainKt")
    // What the start script (bin/api, in the container image) runs the JVM with: the heap is sized from the container's memory
    applicationDefaultJvmArgs = listOf("-XX:MaxRAMPercentage=75", "-Dfile.encoding=UTF-8")
}

// `./gradlew :api:run` is the API for local development, on http://localhost:5204 against the TiDB of `docker compose up tidb` unless DATABASE_URL says
// otherwise. The settings in `.env` at the repository root (see .env.example), the same file `docker compose` gives the API, are in its environment too; a
// variable that is set in the shell wins over the file.
tasks.named<JavaExec>("run") {
    val dotEnv = rootProject.file(".env")
    val fromFile =
        if (dotEnv.isFile) {
            dotEnv.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains('=') }
                .associate { line -> line.substringBefore('=').trim() to line.substringAfter('=').trim().removeSurrounding("\"").removeSurrounding("'") }
        } else {
            emptyMap()
        }
    val defaults =
        mapOf(
            "PORT" to "5204",
            "DATABASE_URL" to "jdbc:mysql://127.0.0.1:4000/bookaspace",
            "DATABASE_USER" to "root",
            "CORS_ORIGINS" to "http://localhost:3000,https://*.asse.devtunnels.ms",
            "COOKIE_SECURE" to "false",
        )
    (defaults + fromFile).forEach { (name, value) -> environment(name, System.getenv(name) ?: value) }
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
