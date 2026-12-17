package app.bookaspace.slices

import app.bookaspace.app.CoreServices
import app.bookaspace.endpoints.admin.users.registerAdminUsers
import app.bookaspace.endpoints.auth.OtpAttemptTracker
import app.bookaspace.endpoints.auth.registerAuth
import app.bookaspace.endpoints.nominalroll.registerNominalRoll
import app.bookaspace.http.Routes
import app.bookaspace.outbox.OutboxHandler

/**
 * The LegacyAuth slice: signing in with a phone number and a code on Telegram, and what the cookie it gives is for (`/Auth/…`, `/NominalRoll/…`,
 * `/Admin/Users/…`).
 *
 * These are the cookie endpoints: `r.anonymous { }` for Login/Verify/Logout and `r.cookie(claim = "Phone") { }` for the rest. Sign in and out with
 * `core.cookies.signIn(call, listOf("Phone" to phone))` / `core.cookies.signOut(call)`. The legacy stores are `core.userRepository`,
 * `core.nominalRollRepository` and `core.otpRepository`.
 */
class LegacyAuthSlice(val core: CoreServices) : Slice() {
    /** The attempts at a code that are left, one for each code, which the sign-in counts. */
    val otpAttempts: OtpAttemptTracker = OtpAttemptTracker()

    override fun routes(r: Routes) {
        registerAuth(r, otpAttempts)
        registerNominalRoll(r)
        registerAdminUsers(r)
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList()

    override fun backgroundJobs(): List<BackgroundJob> = emptyList()

    override fun startupChecks(): List<StartupCheck> = emptyList()
}
