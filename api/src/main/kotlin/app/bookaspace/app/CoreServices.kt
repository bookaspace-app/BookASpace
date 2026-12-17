package app.bookaspace.app

import app.bookaspace.auth.CookieKey
import app.bookaspace.auth.clerk.ClerkOptions
import app.bookaspace.config.Configuration
import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.legacy.PhoneUsers
import app.bookaspace.options.GoogleOptions
import app.bookaspace.options.TelegramOptions
import app.bookaspace.outbox.OutboxHandler
import app.bookaspace.outbox.OutboxOptions
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.slices.Slices
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telegram.TelegramBotClient
import app.bookaspace.telegram.TelegramBotIdentity
import app.bookaspace.tenancy.AuditLog
import app.bookaspace.tenancy.TenantLimits
import app.bookaspace.tenancy.TenantQuotas
import io.ktor.client.HttpClient
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel

/**
 * What every slice shares, made once for an application and passed where it is needed: this is the whole of what a DI container did in the C#, and
 * there is no other way to get at any of it (no global state, so several applications run side by side in one JVM).
 *
 * Everything here is made from the configuration and the [overrides] when the application starts (see [BookASpaceApp]). A slice is given the
 * [CoreServices] when it is made, and builds its own services from it in its own file, once, lazily. A service that other slices need is a
 * property of the slice, reached through [slices]: `core.slices.legacyBookings.bookingService`.
 */
class CoreServices internal constructor(
    val config: Configuration,
    val overrides: AppOverrides,
    val metrics: BookASpaceMetrics,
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

    /** The people the phone number sign-in knows. */
    val phoneUsers: PhoneUsers = PhoneUsers(repos, config)

    /** The slices. */
    val slices: Slices = Slices(this)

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
