package app.bookaspace.fbs.app

import app.bookaspace.fbs.auth.CookieKey
import app.bookaspace.fbs.auth.clerk.ClerkOptions
import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.SchemaValidator
import app.bookaspace.fbs.http.Middleware
import app.bookaspace.fbs.http.Router
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.options.EventOptions
import app.bookaspace.fbs.options.GoogleOptions
import app.bookaspace.fbs.options.TelegramOptions
import app.bookaspace.fbs.outbox.OutboxOptions
import app.bookaspace.fbs.tenancy.TenantLimits
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.engine.connector
import io.ktor.server.response.respond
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
 * The application: `Program.cs`, as a value. [start] does what the C# did before it served the first request, in its order:
 *
 * 1. `ConnectionStrings:db` has to be there (everything is kept in the database).
 * 2. The schema is checked against what this version needs, unless `Startup:ValidateDatabaseSchema` is false: a version whose schema hasn't been applied
 *    fails here, before it takes any traffic. The migrator applies it.
 * 3. The Telegram options are checked, and the webhook is registered (`setWebhook`, with the secret).
 * 4. Clerk's options and Google's are checked.
 * 5. The slices' startup checks run, the background jobs start, and the server listens: on `Urls` (`ASPNETCORE_URLS`), else `ASPNETCORE_HTTP_PORTS`
 *    on all addresses (the container uses 8080), else `http://localhost:5204`. `http://127.0.0.1:0` is a port the system picks, which is [port].
 *
 * [close] is the graceful stop: the server stops taking requests, then the background jobs are cancelled, and what the application holds is closed.
 */
class FbsApp private constructor(
    val core: CoreServices,
    private val server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>,
    private val jobs: List<Job>,
    private val telemetry: AutoCloseable,
    /** Where the server is listening, such as `http://127.0.0.1:50321`. */
    val baseUrl: String,
) : AutoCloseable {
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
        private val log = LoggerFactory.getLogger(FbsApp::class.java)

        /** Starts the application on [config], with what [overrides] puts in the place of its parts. */
        suspend fun start(config: Configuration, overrides: AppOverrides = AppOverrides()): FbsApp {
            // Everything is kept in the database
            val connectionString = config["ConnectionStrings:db"]
            if (connectionString.isNullOrEmpty()) {
                throw IllegalStateException("ConnectionStrings:db is required: everything is kept in the database.")
            }

            val (defaultMetrics, telemetry) = if (overrides.metrics == null) OpenTelemetrySetup.create(config) else null to AutoCloseable { }
            val metrics = overrides.metrics ?: defaultMetrics!!
            val clock = overrides.clock ?: Clock.systemUTC()
            val db = Database.connect(config, metrics)
            val clients = mutableListOf<AutoCloseable>()
            try {
                if (config.getBoolean("Startup:ValidateDatabaseSchema", true)) {
                    val problems = SchemaValidator.findProblems(db)
                    if (problems.isNotEmpty()) {
                        log.error("Database schema does not match what this version needs: {}", problems.joinToString("; "))
                        throw IllegalStateException(
                            "Database schema does not match what this version needs. Apply it with Fbs.DbMigrator before starting the API. " +
                                problems.joinToString("; "),
                        )
                    }

                    log.info("Database schema validation passed.")
                }

                val telegramOptions = TelegramOptions.from(config)
                val telegramHttp = HttpClients.create(overrides.telegramEngine).also { clients += it }
                val googleHttp = HttpClients.create(overrides.googleEngine).also { clients += it }
                val clerkHttp = HttpClients.create(overrides.clerkEngine).also { clients += it }
                val clerkOptions = ClerkOptions.validated(config)
                val googleOptions = GoogleOptions.from(config)
                val keysPath = config["DataProtection:KeysPath"]
                val cookieKey = if (keysPath.isNullOrBlank()) CookieKey.ephemeral() else CookieKey.persisted(keysPath)

                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName("fbs"))
                val core =
                    CoreServices(
                        config, overrides, metrics, clock, db, scope, telegramOptions, googleOptions, clerkOptions, TenantLimits.from(config),
                        OutboxOptions.from(config),
                        // Work that runs after a change is saved, such as telling people about it, is written in the same transaction as the change,
                        // so the events the endpoints publish are turned off
                        EventOptions(enabled = false),
                        telegramHttp, googleHttp, clerkHttp, cookieKey,
                    )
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

        private suspend fun launch(core: CoreServices, telemetry: AutoCloseable, config: Configuration): FbsApp {
            core.telegram.setWebhook(core.telegramOptions.webhookUrl, core.telegramOptions.webhookSecret)

            for (slice in core.slices.all) slice.startupChecks().forEach { it.check() }

            val routes = Routes(core)
            core.slices.all.forEach { it.routes(routes) }
            val router = Router(core, routes.all)
            val middleware: List<Middleware> = core.slices.all.flatMap { it.middleware() }

            val addresses = addressesOf(config)
            val server =
                embeddedServer(
                    Netty,
                    configure = { addresses.forEach { (host, port) -> connector { this.host = host; this.port = port } } },
                ) {
                    core.slices.all.forEach { it.installPlugins(this) }
                    intercept(ApplicationCallPipeline.Call) {
                        val call = call
                        suspend fun run(index: Int) {
                            if (index == middleware.size) router.handle(call) else middleware[index].handle(call) { run(index + 1) }
                        }

                        try {
                            run(0)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            log.error("Unhandled exception in {} {}", call.request.local.method.value, call.request.local.uri, e)
                            if (!call.response.isCommitted) call.respond500()
                        }

                        finish()
                    }
                }

            val jobs = core.slices.all.flatMap { it.backgroundJobs() }.map { job ->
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
            val host = if (connector.host == "0.0.0.0") "localhost" else connector.host
            val app = FbsApp(core, server, jobs, telemetry, "http://$host:${connector.port}")
            log.info("Listening on {}", app.baseUrl)
            return app
        }

        private inline fun ignoring(block: () -> Unit) {
            try {
                block()
            } catch (_: Exception) {
            }
        }

        private suspend fun io.ktor.server.application.ApplicationCall.respond500() {
            respond(io.ktor.http.HttpStatusCode.InternalServerError)
        }

        /** Where to listen, as ASP.NET did: `Urls`, `ASPNETCORE_HTTP_PORTS`, or the port the project has always used. */
        internal fun addressesOf(config: Configuration): List<Pair<String, Int>> {
            val urls = config["Urls"] ?: config["URLS"] ?: config["ASPNETCORE_URLS"]
            if (!urls.isNullOrBlank()) {
                return urls.split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { url ->
                    val uri = runCatching { java.net.URI(url.replace("*", "0.0.0.0").replace("+", "0.0.0.0")) }.getOrNull()
                    if (uri?.host == null || uri.scheme != "http") {
                        log.warn("Not listening on {}: only http addresses are served here (TLS is the proxy's)", url)
                        null
                    } else {
                        uri.host to (if (uri.port == -1) 80 else uri.port)
                    }
                }
            }

            val ports = config["HTTP_PORTS"] ?: config["ASPNETCORE_HTTP_PORTS"]
            if (!ports.isNullOrBlank()) return ports.split(';', ',').mapNotNull { it.trim().toIntOrNull() }.map { "0.0.0.0" to it }
            return listOf("localhost" to 5204)
        }
    }
}
