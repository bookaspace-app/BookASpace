package app.bookaspace.app

import app.bookaspace.config.AppSettings
import app.bookaspace.data.Schema
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.config.ApplicationConfig
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.runBlocking

/**
 * What is run while the image is built, for the JVM to write down the classes the API loads (`-XX:ArchiveClassesAtExit`, see the `Dockerfile`). The API then
 * starts with them loaded and checked already, in less than half the time, and the memory they take is mapped from the file. It is never run in production.
 *
 * It starts the application as `main` does, with a Telegram that says yes to everything, and asks it a few things. There is no database and no network there, so
 * the settings have to turn the schema check off, and what needs the database fails, after loading what it needs to try. What is missed here is only loaded the
 * usual way later: nothing depends on the archive being complete.
 */
fun main() {
    runBlocking {
        val config = ApplicationConfig(null)
        BookASpaceApp.start(config, AppOverrides(telegramEngine = AgreeableEngine(), googleEngine = AgreeableEngine())).use { app ->
            HttpClient(CIO) { expectSuccess = false }.use { http ->
                for (path in listOf("/health", "/openapi/v1.json", "/me", "/facility")) {
                    http.get(app.baseUrl + path) {
                        header(HttpHeaders.AcceptEncoding, "gzip")
                        header(HttpHeaders.Origin, "http://localhost:3000")
                    }.bodyAsBytes()
                }
            }
            // Flyway and the schema check, as far as they get without a database
            try {
                Schema.problems(AppSettings.from(config).database, app.core.db)
            } catch (e: Exception) {
                println("There is no database, as expected: ${e.message}")
            }
        }
    }
}

/** Answers every request the way Telegram does when all is well. */
private class AgreeableEngine : HttpClientEngineBase("agreeable") {
    override val config = HttpClientEngineConfig()

    @InternalAPI
    override suspend fun execute(data: HttpRequestData): HttpResponseData =
        HttpResponseData(
            HttpStatusCode.OK, GMTDate(), headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()), HttpProtocolVersion.HTTP_1_1,
            ByteReadChannel("""{"ok":true,"result":true}"""), callContext(),
        )
}
