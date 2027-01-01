package app.bookaspace.app

import app.bookaspace.auth.CookieKey
import app.bookaspace.config.AppSettings
import app.bookaspace.data.Database
import app.bookaspace.data.Schema
import app.bookaspace.telemetry.inSpan
import io.ktor.server.config.ApplicationConfig
import io.ktor.server.engine.connector
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import java.time.Clock
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

/**
 * The application, as a value. [start] does this before it serves the first request, in this order:
 *
 * 1. The settings are read and checked ([AppSettings]): what is missing or wrong stops it here.
 * 2. The schema is checked against what this version needs, unless `validateDatabaseSchema` is false: a version whose schema hasn't been applied
 *    fails here, before it takes any traffic. The migrator applies it.
 * 3. The Telegram webhook is registered (`setWebhook`, with the secret).
 * 4. The background jobs start, and the server listens on `ktor.deployment.host` and `ktor.deployment.port`. Port 0 is one the system picks, which is [port].
 *
 * [close] is the graceful stop: the server stops taking requests, then the background jobs are cancelled, and what the application holds is closed.
 */
class BookASpaceApp private constructor(
    val core: CoreServices,
    private val server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>,
    private val jobs: List<Job>,
    private val telemetry: AutoCloseable,
    /** Where the server is listening, such as `http://127.0.0.1:50321`. */
    val baseUrl: String,
) : AutoCloseable {
    /** The Ktor application, whose routes are the API's (see [module]). */
    val application: io.ktor.server.application.Application get() = server.application

    val port: Int get() = baseUrl.substringAfterLast(':').toInt()

    private var stopped = false

    /** Stops the application, gracefully (the server first, then what runs in the background). */
    @Synchronized
    fun stop() {
        if (stopped) return
        stopped = true
        server.stop(gracePeriodMillis = 500, timeoutMillis = 5_000)
        runBlocking {
            jobs.forEach { it.cancel() }
            withTimeoutOrNull(5_000) { jobs.forEach { it.join() } }
        }
        core.close()
        telemetry.close()
    }

    override fun close() = stop()

    companion object {
        private val log = LoggerFactory.getLogger(BookASpaceApp::class.java)

        /** Starts the application on [config], with what [overrides] puts in the place of its parts. */
        suspend fun start(config: ApplicationConfig, overrides: AppOverrides = AppOverrides()): BookASpaceApp {
            // Ktor 3.6.3's optimized pipeline can leave the previous request's OTel scope on the
            // Netty thread, suppressing later server spans on a keep-alive connection. Ktor reads
            // this once, before the first pipeline executes (including the webhook client).
            // https://github.com/open-telemetry/opentelemetry-java-instrumentation/issues/16430
            System.setProperty("io.ktor.internal.disable.sfg", "true")
            val settings = AppSettings.from(config)

            val (defaultMetrics, telemetry) = if (overrides.metrics == null) OpenTelemetrySetup.create(overrides.telemetryProperties) else null to AutoCloseable { }
            val metrics = overrides.metrics ?: defaultMetrics!!
            val clock = overrides.clock ?: Clock.systemUTC()
            val openTelemetry = metrics.openTelemetry
            val db = Database(settings.database, metrics)
            val clients = mutableListOf<AutoCloseable>()
            try {
                if (settings.validateDatabaseSchema) {
                    val problems = metrics.tracer.inSpan("startup.validate_schema") { Schema.problems(settings.database, db) }
                    if (problems.isNotEmpty()) {
                        log.error("Database schema does not match what this version needs: {}", problems.joinToString("; "))
                        throw IllegalStateException(
                            "Database schema does not match what this version needs. Apply it with the migrator (`migrator apply`) before starting the API. " +
                                problems.joinToString("; "),
                        )
                    }

                    log.info("Database schema validation passed.")
                }

                val telegramHttp = HttpClients.create(overrides.telegramEngine, openTelemetry).also { clients += it }
                val googleHttp = HttpClients.create(overrides.googleEngine, openTelemetry).also { clients += it }
                val keysPath = settings.cookie.keysPath
                val cookieKey = if (keysPath.isNullOrBlank()) CookieKey.ephemeral() else CookieKey.persisted(keysPath)

                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName("bookaspace"))
                val core =
                    CoreServices(settings, overrides, metrics, clock, db, scope, telegramHttp, googleHttp, cookieKey)
                try {
                    return launch(core, telemetry, config)
                } catch (e: Throwable) {
                    core.close()
                    throw e
                }
            } catch (e: Throwable) {
                // Nothing of it is left running if it could not start
                for (client in clients) ignoring { client.close() }
                ignoring { db.close() }
                telemetry.close()
                throw e
            }
        }

        private suspend fun launch(core: CoreServices, telemetry: AutoCloseable, config: ApplicationConfig): BookASpaceApp {
            core.metrics.tracer.inSpan("startup.register_webhook") {
                core.telegram.setWebhook(core.settings.telegram.webhookUrl, core.settings.telegram.webhookSecret)
            }

            val host = config.property("ktor.deployment.host").getString()
            val port = config.property("ktor.deployment.port").getString().toInt()
            val server =
                embeddedServer(
                    Netty,
                    configure = { connector { this.host = host; this.port = port } },
                ) { module(core) }

            val jobs = core.backgroundJobs.map { job ->
                core.scope.launch(CoroutineName(job.name)) {
                    try {
                        job.run(this)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        log.error("The background job {} failed", job.name, e)
                    }
                }
            }

            server.start(wait = false)
            val connector = server.engine.resolvedConnectors().first()
            val address = if (connector.host == "0.0.0.0") "localhost" else connector.host
            val app = BookASpaceApp(core, server, jobs, telemetry, "http://$address:${connector.port}")
            log.info("Listening on {}", app.baseUrl)
            return app
        }

        private inline fun ignoring(block: () -> Unit) {
            try {
                block()
            } catch (_: Exception) {
            }
        }
    }
}
