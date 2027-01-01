package app.bookaspace.app

import app.bookaspace.auth.CookieKey
import app.bookaspace.auth.clerkKeys
import app.bookaspace.bookings.TenantBookings
import app.bookaspace.calendarsync.CalendarBookingSync
import app.bookaspace.calendarsync.CalendarConnector
import app.bookaspace.calendarsync.CalendarReconciler
import app.bookaspace.calendarsync.GoogleCalendar
import app.bookaspace.calendarsync.ServiceAccountTokens
import app.bookaspace.claims.MemberClaims
import app.bookaspace.notifications.TelegramBookingNotifier
import app.bookaspace.notifications.TelegramThrottle
import app.bookaspace.outbox.OutboxDispatcher
import app.bookaspace.telegramlinks.TelegramLinker
import app.bookaspace.telemetry.DatabaseGauges
import app.bookaspace.config.AppSettings
import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.legacy.PhoneUsers
import app.bookaspace.outbox.OutboxHandler
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telegram.TelegramBotClient
import app.bookaspace.telegram.TelegramBotIdentity
import app.bookaspace.tenancy.AuditLog
import app.bookaspace.tenancy.TenantQuotas
import com.auth0.jwk.JwkProvider
import io.ktor.client.HttpClient
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel

/** Work that runs for as long as the application does. It is cancelled when the application stops. */
class BackgroundJob(val name: String, val run: suspend CoroutineScope.() -> Unit)

/**
 * What the application is made of, built once from the configuration and the [overrides] when it starts (see [BookASpaceApp]) and passed to every route
 * function. There is no global state, so several applications run side by side in one JVM.
 */
class CoreServices internal constructor(
    val settings: AppSettings,
    val overrides: AppOverrides,
    val metrics: BookASpaceMetrics,
    /** The time, which a test can set. Take it for "now": `clock.instant()`. */
    val clock: Clock,
    val db: Database,
    /** What background work runs in: cancelled when the application stops. */
    val scope: CoroutineScope,
    /** The client that talks to Telegram, which is what [telegram] sends through. */
    val telegramHttp: HttpClient,
    /** For the Google Calendar API (the Google Calendar client is built on this). */
    val googleHttp: HttpClient,
    val cookieKey: CookieKey,
) : AutoCloseable {
    val telegram: TelegramBotClient = TelegramBotClient(settings.telegram.token, telegramHttp)

    /** The bot's own name, kept once it is known. */
    val telegramIdentity: TelegramBotIdentity = TelegramBotIdentity(telegram, settings.telegram.botUsername)

    /** The keys Clerk signs tokens with, fetched when a token is first checked. Only with Clerk turned on. */
    val clerkKeys: JwkProvider by lazy { clerkKeys(settings.clerk, metrics.openTelemetry?.getTracer(BookASpaceMetrics.METER_NAME)) }

    val outboxSignal: OutboxSignal = OutboxSignal()

    /** One repository for each aggregate. */
    val repos: Repositories = Repositories(db)

    val outbox: OutboxWriter = OutboxWriter(repos, clock)

    /** The messages that say a booking's event in the calendar is out of date. */
    val calendarOutbox: CalendarOutbox = CalendarOutbox(repos, outbox)

    val audit: AuditLog = AuditLog(repos, clock)

    val quotas: TenantQuotas = TenantQuotas(repos, settings.limits, metrics, clock)

    /** The people the phone number sign-in knows. */
    val phoneUsers: PhoneUsers = PhoneUsers(repos, settings.phoneTenantSlug)

    val databaseGauges: DatabaseGauges = DatabaseGauges(metrics.meter, clock)


    /** Connects accounts to Telegram chats: for `/me/telegram`, the bot, and claiming a place. */
    val linker: TelegramLinker = TelegramLinker(repos, telegramIdentity, metrics, clock)

    /** Claiming a place from before accounts, which the bot completes. */
    val claims: MemberClaims = MemberClaims(repos, telegramIdentity, metrics, clock, audit, linker)

    /** The bookings of an organisation, made by its members. */
    val tenantBookings: TenantBookings = TenantBookings(repos, outboxSignal, outbox, calendarOutbox, metrics, clock)

    /**
     * The Google Calendar client, made when first used from the service account (a credential that isn't one fails there). A test that replaces
     * the Google engine replaces the calendar client too, so no access token is asked for.
     */
    val calendar: GoogleCalendar by lazy {
        val tokens = if (overrides.googleEngine != null) null else ServiceAccountTokens.from(googleHttp, settings.google)
        GoogleCalendar(googleHttp, tokens)
    }

    val connector: CalendarConnector by lazy { CalendarConnector(repos, calendar, outboxSignal, audit, settings.google, clock) }

    private val calendarSync: CalendarBookingSync by lazy { CalendarBookingSync(repos, calendar, metrics, clock) }

    /** Keeps what is sent to Telegram, all of it together, to what it allows a bot. */
    private val telegramNotifier: TelegramBookingNotifier by lazy { TelegramBookingNotifier(repos, telegram, TelegramThrottle(settings.telegram.messagesPerSecond), metrics) }

    /** One handler for each message type the dispatcher is given. */
    val outboxHandlers: List<OutboxHandler> by lazy { listOf(telegramNotifier, calendarSync) }

    val backgroundJobs: List<BackgroundJob> =
        listOf(
            BackgroundJob("database-gauges") { DatabaseGauges.keepUpToDate(databaseGauges, repos, settings.databaseGaugesInterval) },
            BackgroundJob("outbox-dispatcher") { OutboxDispatcher(repos, { outboxHandlers }, outboxSignal, settings.outbox, metrics, clock).run() },
            BackgroundJob("calendar-reconciler") { CalendarReconciler(repos, outboxSignal, settings.outbox, settings.calendarSync, clock).run() },
        )

    override fun close() {
        scope.cancel("The application is stopping.")
        databaseGauges.close()
        telegramHttp.close()
        googleHttp.close()
        db.close()
    }
}
