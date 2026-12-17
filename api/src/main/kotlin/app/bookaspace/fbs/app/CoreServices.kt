package app.bookaspace.fbs.app

import app.bookaspace.fbs.auth.AuthScheme
import app.bookaspace.fbs.auth.CookieAuthentication
import app.bookaspace.fbs.auth.CookieKey
import app.bookaspace.fbs.auth.clerk.ClerkAuthentication
import app.bookaspace.fbs.auth.clerk.ClerkOptions
import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.Repositories
import app.bookaspace.fbs.http.RateLimiter
import app.bookaspace.fbs.options.EventOptions
import app.bookaspace.fbs.options.GoogleOptions
import app.bookaspace.fbs.options.TelegramOptions
import app.bookaspace.fbs.outbox.OutboxHandler
import app.bookaspace.fbs.outbox.OutboxOptions
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.outbox.OutboxWriter
import app.bookaspace.fbs.outbox.CalendarOutbox
import app.bookaspace.fbs.repository.DatabaseFacilityRepository
import app.bookaspace.fbs.repository.DatabaseNominalRollRepository
import app.bookaspace.fbs.repository.DatabaseOtpRepository
import app.bookaspace.fbs.repository.DatabaseUserRepository
import app.bookaspace.fbs.repository.DefaultTenant
import app.bookaspace.fbs.slices.Slices
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.telegram.TelegramBotClient
import app.bookaspace.fbs.telegram.TelegramBotIdentity
import app.bookaspace.fbs.tenancy.AuditLog
import app.bookaspace.fbs.tenancy.RequireAdmin
import app.bookaspace.fbs.tenancy.ResolveTenant
import app.bookaspace.fbs.tenancy.TenantLimits
import app.bookaspace.fbs.tenancy.TenantQuotas
import io.ktor.client.HttpClient
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel

/**
 * What every slice shares, made once for an application and passed where it is needed: this is the whole of what a DI container did in the C#, and
 * there is no other way to get at any of it (no global state, so several applications run side by side in one JVM).
 *
 * Everything here is made from the configuration and the [overrides] when the application starts (see [FbsApp]). A slice is given the
 * [CoreServices] when it is made, and builds its own services from it in its own file, once, lazily. A service that other slices need is a
 * property of the slice, reached through [slices]: `core.slices.legacyBookings.bookingService`.
 */
class CoreServices internal constructor(
    val config: Configuration,
    val overrides: AppOverrides,
    val metrics: FbsMetrics,
    /** The time, which a test can set. Take it for "now": `clock.instant()`. */
    val clock: Clock,
    val db: Database,
    /** What background work runs in: cancelled when the application stops. */
    val scope: CoroutineScope,
    val telegramOptions: TelegramOptions,
    val googleOptions: GoogleOptions,
    val clerkOptions: ClerkOptions,
    val limits: TenantLimits,
    val outboxOptions: OutboxOptions,
    val eventOptions: EventOptions,
    /** The client that talks to Telegram, which is what [telegram] sends through. */
    val telegramHttp: HttpClient,
    /** For the Google Calendar API (the Calendar slice builds its client on this). */
    val googleHttp: HttpClient,
    /** For fetching Clerk's keys. */
    val clerkHttp: HttpClient,
    val cookieKey: CookieKey,
) : AutoCloseable {
    val telegram: TelegramBotClient = TelegramBotClient(telegramOptions.token, telegramHttp, telegramOptions.baseUrl)

    /** The bot's own name, kept once it is known. */
    val telegramIdentity: TelegramBotIdentity = TelegramBotIdentity(telegram, telegramOptions.botUsername)

    val outboxSignal: OutboxSignal = OutboxSignal()

    /** One repository for each aggregate. */
    val repos: Repositories = Repositories(db)

    val outbox: OutboxWriter = OutboxWriter(db, clock)

    /** The messages that say a booking's event in the calendar is out of date. */
    val calendarOutbox: CalendarOutbox = CalendarOutbox(db, outbox)

    val audit: AuditLog = AuditLog(db, clock)

    val quotas: TenantQuotas = TenantQuotas(db, limits, metrics, clock)

    /** The tenant that the phone number sign-in is for: `Storage:TenantSlug`. */
    val defaultTenant: DefaultTenant = DefaultTenant(db, config)

    // The legacy stores, which are those of the default tenant
    val userRepository: DatabaseUserRepository = DatabaseUserRepository(db, defaultTenant)
    val facilityRepository: DatabaseFacilityRepository = DatabaseFacilityRepository(db, defaultTenant)
    val nominalRollRepository: DatabaseNominalRollRepository = DatabaseNominalRollRepository(db, defaultTenant)
    val otpRepository: DatabaseOtpRepository = DatabaseOtpRepository(db, clock)

    /** The cookie scheme: [CookieAuthentication.signIn] and [CookieAuthentication.signOut] are how the phone number sign-in starts and ends a session. */
    val cookies: CookieAuthentication =
        CookieAuthentication(
            cookieKey,
            clock,
            domain = if (config.isProduction) ".bookaspace.app" else null,
            secure = config.isProduction,
        )

    /** The Clerk scheme, or null when Clerk is turned off (nothing for Clerk is registered then). */
    val clerkScheme: ClerkAuthentication? = if (clerkOptions.enabled) ClerkAuthentication(clerkOptions, clerkHttp, metrics, clock) else null

    /**
     * The scheme that endpoints without one of their own use: the cookie, or the scheme a test puts in its place
     * ([AppOverrides.extraAuthentication], which also becomes the default scheme in the C# tests).
     */
    val defaultScheme: AuthScheme = overrides.extraAuthentication ?: cookies

    internal val resolveTenant = ResolveTenant(this)
    internal val requireAdmin = RequireAdmin()

    /** The slices. */
    val slices: Slices = Slices(this)

    /** Who limits how often things are done, for the endpoints of the old router. The Ktor routes use `limited { }`. */
    @Suppress("DEPRECATION")
    val rateLimiter: RateLimiter = app.bookaspace.fbs.ratelimiting.FbsRateLimiter(config, metrics)

    /** The handlers of every slice, for the dispatcher. */
    val outboxHandlers: List<OutboxHandler> by lazy { slices.all.flatMap { it.outboxHandlers() } }

    override fun close() {
        scope.cancel("The application is stopping.")
        slices.close()
        telegramHttp.close()
        googleHttp.close()
        clerkHttp.close()
        db.close()
    }
}
