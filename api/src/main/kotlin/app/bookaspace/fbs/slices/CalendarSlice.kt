package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.calendarsync.CalendarBookingSync
import app.bookaspace.fbs.calendarsync.CalendarConnector
import app.bookaspace.fbs.calendarsync.CalendarReconciler
import app.bookaspace.fbs.calendarsync.CalendarSyncOptions
import app.bookaspace.fbs.calendarsync.GoogleCalendar
import app.bookaspace.fbs.calendarsync.ServiceAccountTokens
import app.bookaspace.fbs.endpoints.org.calendar.registerOrgCalendar
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

/**
 * The Calendar slice: copying bookings to organisations' Google Calendars (`CalendarSync/…`: the connector, the outbox handler `calendar.booking`, the
 * reconciler, the planner and the verification code) and `Endpoints/Org/Calendar/…`.
 *
 * The Google API is called through `core.googleHttp` (a test replaces its engine with `AppOverrides.googleEngine`, and then no access token is asked for,
 * as the C# tests replaced the calendar service), as the service account in `Google:ServiceAccountJsonCredential`.
 */
class CalendarSlice(val core: CoreServices) : Slice() {
    /**
     * The client, made when first used from the service account (a credential that isn't one fails there, as making the Google client did).
     */
    val calendar: GoogleCalendar by lazy {
        val tokens = if (core.overrides.googleEngine != null) null else ServiceAccountTokens.from(core.googleHttp, core.googleOptions)
        GoogleCalendar(core.googleHttp, tokens)
    }

    val connector: CalendarConnector by lazy { CalendarConnector(core.db, calendar, core.outboxSignal, core.audit, core.googleOptions, core.clock) }

    private val sync: CalendarBookingSync by lazy { CalendarBookingSync(core.db, calendar, core.metrics, core.clock) }

    override fun routes(r: Routes) {
        registerOrgCalendar(r, connector)
    }

    override fun outboxHandlers(): List<OutboxHandler> = listOf(sync)

    override fun backgroundJobs(): List<BackgroundJob> =
        listOf(
            BackgroundJob("calendar-reconciler") {
                CalendarReconciler(core.db, core.outboxSignal, core.outboxOptions, CalendarSyncOptions.from(core.config), core.clock).run()
            },
        )
}
