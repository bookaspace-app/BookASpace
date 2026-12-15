package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.endpoints.admin.users.registerAdminUsers
import app.bookaspace.fbs.endpoints.auth.OtpAttemptTracker
import app.bookaspace.fbs.endpoints.auth.registerAuth
import app.bookaspace.fbs.endpoints.facility.registerFacility
import app.bookaspace.fbs.endpoints.nominalroll.registerNominalRoll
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
    /** The attempts at a code that are left, one for each code, which the sign-in counts. */
    val otpAttempts: OtpAttemptTracker = OtpAttemptTracker()

    override fun routes(r: Routes) {
        registerAuth(r, otpAttempts)
        registerFacility(r)
        registerNominalRoll(r)
        registerAdminUsers(r)
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList()

    override fun backgroundJobs(): List<BackgroundJob> = emptyList()

    override fun startupChecks(): List<StartupCheck> = emptyList()
}
