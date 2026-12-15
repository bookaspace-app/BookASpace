package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

/**
 * The LegacyAuth slice: a stub, for the agent that ports it to fill in. This file is the only one of the foundation that the slice edits.
 *
 * It owns: `Endpoints/Auth/…` (Login, Verify, Logout, Me, `OtpAttemptTracker`), `Endpoints/Facility/…`, `Endpoints/NominalRoll/…`, `Endpoints/Admin/Users/…`, and the tests that go with them (`AuthTests` and the like).
 *
 * These are the cookie endpoints: `r.anonymous { }` for Login/Verify/Logout and `r.cookie(claim = "Phone") { }` for the rest. Sign in and out with
 * `core.cookies.signIn(call, listOf("Phone" to phone))` / `core.cookies.signOut(call)`. The legacy stores are `core.userRepository`, `core.facilityRepository`,
 * `core.nominalRollRepository` and `core.otpRepository`. `Facility/TimeSlots` needs the booking service: `core.slices.legacyBookings.bookingService`.
 *
 * Put the slice's endpoints, services, handlers and jobs in files of their own (packages after the C# namespaces, in lower case), and only
 * register them below. Everything here is called already: nothing else has to be wired.
 */
class LegacyAuthSlice(val core: CoreServices) : Slice() {
    /** The attempts at a code that are left, one for each code (`OtpAttemptTracker`), if another slice needs it; otherwise keep it private to the endpoints. */
    override fun routes(r: Routes) {
        // TODO(LegacyAuth): register the endpoints, by who may call them:
        //   r.anonymous { post<Request>("/Path", validator) { ... } }
        //   r.cookie(claim = "Phone") { get("/Path") { ... } }
        //   r.clerk { get("/Path") { ... } }
        //   r.tenant { get("/Path") { ... }; admin { post<Request>("/Path", validator) { ... } } }
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList() // TODO(LegacyAuth): the handlers of this slice's message types, if any

    override fun backgroundJobs(): List<BackgroundJob> = emptyList() // TODO(LegacyAuth): BackgroundJob("name") { ... } for what runs for as long as the application does

    override fun startupChecks(): List<StartupCheck> = emptyList() // TODO(LegacyAuth): what has to hold before requests are served
}
