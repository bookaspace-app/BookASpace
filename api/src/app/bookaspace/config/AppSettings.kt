@file:UseSerializers(IsoDuration::class)

package app.bookaspace.config

import app.bookaspace.auth.clerk.ClerkOptions
import app.bookaspace.calendarsync.CalendarSyncOptions
import app.bookaspace.calendarsync.GoogleOptions
import app.bookaspace.mcp.McpOptions
import app.bookaspace.telegram.TelegramOptions
import app.bookaspace.outbox.OutboxOptions
import app.bookaspace.tenancy.TenantLimits
import io.ktor.server.config.ApplicationConfig
import io.ktor.server.config.ApplicationConfigurationException
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.config.getAs
import java.time.Duration
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/**
 * Everything the API is set up with, read from the `bookaspace` section of `application.yaml`, where each value takes its default or an environment variable
 * (`DATABASE_URL`, `TELEGRAM_TOKEN`, ...). A value that is left out of the file takes the default written here.
 */
@Serializable
class AppSettings(
    val database: DatabaseSettings,
    val telegram: TelegramOptions,
    val google: GoogleOptions,
    val clerk: ClerkOptions = ClerkOptions(),
    val mcp: McpOptions = McpOptions(),
    val limits: TenantLimits = TenantLimits(),
    val outbox: OutboxOptions = OutboxOptions(),
    val calendarSync: CalendarSyncOptions = CalendarSyncOptions(),
    val cookie: CookieSettings = CookieSettings(),
    /** The origins of the web app, separated by commas. A `*.` in front of a host is any subdomain of it. */
    val corsOrigins: String = "https://bookaspace.app,https://*.bookaspace.pages.dev",
    /** Whether a database that doesn't match what this version needs stops it from starting. */
    val validateDatabaseSchema: Boolean = true,
    /** Everything can be read and nothing changed, so that the data can be moved. */
    val readOnly: Boolean = false,
    /** Whether the rate limits are applied. */
    val rateLimits: Boolean = true,
    /** Believe `X-Forwarded-For` and `X-Forwarded-Proto`. Only for an API that can be reached through a reverse proxy alone, as the proxy is what makes them true. */
    val trustProxyHeaders: Boolean = false,
    /** How often the gauges that count rows in the database are refreshed. Zero or less turns them off. */
    val databaseGaugesInterval: Duration = Duration.ofSeconds(30),
    /** The organisation the phone number sign-in is for. It has no default: the phone number sign-in needs it. */
    val phoneTenantSlug: String? = null,
) {
    init {
        require(!mcp.enabled || clerk.enabled) { "MCP_RESOURCE_URL needs CLERK_ISSUER: AI assistants sign people in with Clerk." }
    }

    val corsOriginList: List<String> get() = corsOrigins.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    companion object {
        /** Reads [config] and checks it, with the problem in the message of what is thrown. */
        fun from(config: ApplicationConfig): AppSettings =
            try {
                // A `$?NAME` of the yaml file that is not set is a key without a value, which the decoder reads as a null for a setting that has a default: leave those out
                val present = MapApplicationConfig()
                for (key in config.keys()) config.propertyOrNull(key)?.getString()?.let { present.put(key, it) }
                present.property("bookaspace").getAs<AppSettings>()
            } catch (e: Exception) {
                if (e !is SerializationException && e !is ApplicationConfigurationException) throw e
                throw IllegalStateException("A setting is missing or wrong: ${e.message} Application.yaml has the environment variable of each setting.", e)
            }
    }
}

/**
 * The database, by one JDBC URL for MySQL or TiDB, with the login in it, such as `jdbc:mysql://127.0.0.1:4000/bookaspace?user=app&password=secret`. A `&`, `%`,
 * `+` or other reserved character in a value has to be percent-encoded. The migrator and the importer take the same URL from the same variable.
 */
@Serializable
class DatabaseSettings(
    val url: String,
    val maxPoolSize: Int = 20,
    /** How long to wait for a connection before giving up. */
    val connectionTimeout: Duration = Duration.ofSeconds(30),
) {
    init {
        require(url.startsWith("jdbc:mysql:")) { "DATABASE_URL has to be a JDBC URL for MySQL, such as jdbc:mysql://127.0.0.1:4000/bookaspace?user=app" }
    }

    /** The name of the database in [url], or null if it names none. */
    val name: String? get() = parts.groupValues[2].ifEmpty { null }

    /** The same server and login, in the database [name], or in none if it is null. */
    fun inDatabase(name: String?): DatabaseSettings = DatabaseSettings(parts.groupValues[1] + (name?.let { "/$it" } ?: "") + parts.groupValues[3], maxPoolSize, connectionTimeout)

    /** Without the login, which must not end up in a log. */
    override fun toString(): String = "DatabaseSettings(${url.substringBefore('?').replace(Regex("//[^/]*@"), "//")})"

    private val parts get() = URL_PARTS.matchEntire(url) ?: throw IllegalArgumentException("DATABASE_URL is not a JDBC URL")
}

/** The hosts, the database, and the properties of a JDBC URL. */
private val URL_PARTS = Regex("""(jdbc:mysql://[^/?]*)(?:/([^?]*))?(\?.*)?""")

/** The cookie of the phone number sign-in. */
@Serializable
class CookieSettings(
    /** Whether the cookie is only sent over https. Turn it off to sign in over http. */
    val secure: Boolean = true,
    /** The domain the cookie is for, such as `.bookaspace.app` to share it with the subdomains. Without it, only the host that set it. */
    val domain: String? = null,
    /** Where its key is kept. Keep it on a volume to keep people signed in through a deploy. Without it, a new key is made every time it starts. */
    val keysPath: String? = null,
)
