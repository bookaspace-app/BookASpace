package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

/**
 * The Calendar slice: a stub, for the agent that ports it to fill in. This file is the only one of the foundation that the slice edits.
 *
 * It owns: `CalendarSync/…` (`CalendarConnector`, `CalendarBookingSync` (an outbox handler), `CalendarReconciler` (a background job), `CalendarSyncPlanner`, `CalendarVerification`, `GoogleCalendar`) and `Endpoints/Org/Calendar/…`, with their tests.
 *
 * The Google API goes through `core.googleHttp` (a test replaces its engine with `AppOverrides.googleEngine`), configured by `core.googleOptions`. The test fake is
 * `FakeGoogle` in the test fixtures: fill in the placeholder there. `core.calendarOutbox` and `CalendarBookingPayload` are in the foundation.
 * `CalendarSyncOptions` (`CalendarSync` section) is this slice's.
 *
 * Put the slice's endpoints, services, handlers and jobs in files of their own (packages after the C# namespaces, in lower case), and only
 * register them below. Everything here is called already: nothing else has to be wired.
 */
class CalendarSlice(val core: CoreServices) : Slice() {
    override fun routes(r: Routes) {
        // TODO(Calendar): register the endpoints, by who may call them:
        //   r.anonymous { post<Request>("/Path", validator) { ... } }
        //   r.cookie(claim = "Phone") { get("/Path") { ... } }
        //   r.clerk { get("/Path") { ... } }
        //   r.tenant { get("/Path") { ... }; admin { post<Request>("/Path", validator) { ... } } }
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList() // TODO(Calendar): the handlers of this slice's message types, if any

    override fun backgroundJobs(): List<BackgroundJob> = emptyList() // TODO(Calendar): BackgroundJob("name") { ... } for what runs for as long as the application does

    override fun startupChecks(): List<StartupCheck> = emptyList() // TODO(Calendar): what has to hold before requests are served
}
