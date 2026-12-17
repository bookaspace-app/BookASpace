package app.bookaspace.testing

import app.bookaspace.app.AppOverrides
import app.bookaspace.app.BookASpaceApp
import app.bookaspace.auth.AuthScheme
import app.bookaspace.config.Configuration
import app.bookaspace.telemetry.BookASpaceMetrics
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import java.time.Clock
import kotlinx.coroutines.runBlocking

/**
 * Runs the real API on a real (embedded) server on a port the system picks, with Google Calendar and Telegram faked at the HTTP level, and no database,
 * so it doesn't start: [DatabaseApiFactory] is the one with a database. This is the Kotlin `WebApplicationFactory<Program>`.
 *
 * The app starts on first use ([createClient], [app]), so the fakes and settings can be set up before then; a failure to start is thrown from there.
 * A factory is cheap, and any number run side by side in one JVM. It is closeable: it closes its clients, then stops the app. A test class makes one
 * of its own and closes it after its tests (`@TestInstance(PER_CLASS)`, `@AfterAll`).
 *
 * @param metrics What the app records its metrics with: pass `MetricsRecorder().metrics` to look at them.
 * @param clock The time the app takes "now" from.
 */
open class ApiFactory(private val metrics: BookASpaceMetrics? = null, private val clock: Clock? = null) : AutoCloseable {
    /** The hosting environment the API runs in. */
    protected open val environmentName: String get() = "Development"

    val google = FakeGoogle()
    val telegram = FakeTelegram()

    /** Stands in for the address of the connection a request came over (see `AppOverrides.remoteAddress`); set before the first client is made. */
    @Volatile
    var remoteAddress: ((io.ktor.server.application.ApplicationCall) -> String?)? = null

    private val settings = linkedMapOf<String, String>()
    private val clients = mutableListOf<HttpClient>()

    @Volatile
    private var started: BookASpaceApp? = null

    /** `UseSetting`: a configuration value for the app, before it starts. */
    fun useSetting(key: String, value: String) {
        check(started == null) { "The app has started: settings have to be made before the first client is made." }
        settings[key] = value
    }

    /** The settings this factory gives the app, in the order of the layers: the base's, then those of a subclass (`ConfigureWebHost`). Override and call `super`. */
    protected open fun configure() {
        useSetting("Google:ServiceAccountJsonCredential", "unused")
        useSetting("Telegram:Token", "123456:test-token")
        useSetting("Telegram:WebhookUrl", "https://bookaspace.test/Bot")
        useSetting("Telegram:WebhookSecret", TELEGRAM_WEBHOOK_SECRET)
        // A port the system picks, so that any number of apps run side by side
        useSetting("Urls", "http://127.0.0.1:0")
    }

    /** The scheme that becomes the app's default one: the `X-Test-Phone` header. A subclass can return null to run with the real cookie scheme. */
    protected open val authentication: AuthScheme? get() = TestAuthScheme()

    /** The running app, which is started the first time it is asked for. */
    val app: BookASpaceApp
        @Synchronized
        get() {
            started?.let { return it }
            configure()
            val configuration = Configuration.load(environment = emptyMap(), overrides = settings, environmentName = environmentName)
            val overrides = AppOverrides(
                telegramEngine = telegram.engine,
                googleEngine = google.engine,
                clerkEngine = null,
                extraAuthentication = authentication,
                sessionAuthentication = if (authentication != null) ({ testPhoneSession() }) else null,
                metrics = metrics,
                clock = clock,
                remoteAddress = remoteAddress,
            )
            return runBlocking { BookASpaceApp.start(configuration, overrides) }.also { started = it }
        }

    /** A client of the app, which follows no redirects and refuses nothing (a status is never an exception). It is closed with the factory. */
    fun createClient(): HttpClient {
        val baseUrl = app.baseUrl
        val client = HttpClient(CIO) {
            followRedirects = false
            expectSuccess = false
            install(HttpTimeout) { requestTimeoutMillis = 60_000 }
            defaultRequest { url(baseUrl) }
        }
        synchronized(clients) { clients += client }
        return client
    }

    /** A client that is signed in as the phone number, with the `X-Test-Phone` header. */
    fun createClientFor(phone: String): HttpClient {
        val baseUrl = app.baseUrl
        val client = HttpClient(CIO) {
            followRedirects = false
            expectSuccess = false
            install(HttpTimeout) { requestTimeoutMillis = 60_000 }
            defaultRequest {
                url(baseUrl)
                header(TestAuthScheme.PHONE_HEADER, phone)
            }
        }
        synchronized(clients) { clients += client }
        return client
    }

    override fun close() {
        synchronized(clients) {
            clients.forEach { it.close() }
            clients.clear()
        }
        started?.close()
        started = null
        onClose()
    }

    /** Keeps a client of the app to close it with the factory. */
    protected fun register(client: HttpClient) {
        synchronized(clients) { clients += client }
    }

    /** What a subclass frees as well. */
    protected open fun onClose() {}

    companion object {
        /** The secret the API registers with Telegram and expects on bot updates. */
        const val TELEGRAM_WEBHOOK_SECRET = "test-webhook-secret-0123456789"
    }
}

/** The same API running as it does when deployed, for things that only differ in production. */
class ProductionApiFactory(metrics: BookASpaceMetrics? = null, clock: Clock? = null) : DatabaseApiFactory(metrics, clock) {
    override val environmentName: String get() = "Production"
}
