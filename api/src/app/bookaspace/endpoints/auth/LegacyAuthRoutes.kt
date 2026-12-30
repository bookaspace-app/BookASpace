package app.bookaspace.endpoints.auth

import app.bookaspace.app.CoreServices
import app.bookaspace.auth.AuthProviders
import app.bookaspace.auth.BookASpaceSession
import app.bookaspace.data.PhoneNumbers
import app.bookaspace.http.Invalid
import app.bookaspace.http.ProblemError
import app.bookaspace.http.postJson
import app.bookaspace.legacy.LoginCode
import app.bookaspace.legacy.PHONE_CLAIM
import app.bookaspace.legacy.RosterEntry
import app.bookaspace.legacy.phone
import app.bookaspace.members.MemberRole
import app.bookaspace.openapi.named
import app.bookaspace.openapi.needsSignIn
import app.bookaspace.openapi.respondsNoContent
import app.bookaspace.telegram.ChatId
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.JsonSchema
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.sessions.clear
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import java.security.SecureRandom
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("app.bookaspace.endpoints.auth")
private val random = SecureRandom()

@Serializable
@JsonSchema.Title("AuthLoginPostRequest")
class LoginRequest(val phone: String? = null)

@Serializable
@JsonSchema.Title("AuthVerifyPostRequest")
class VerifyRequest(val phone: String? = null, val code: String? = null)

@Serializable
@JsonSchema.Title("Roster")
class RosterResponse(val teamName: String?, val name: String, val phone: String?, val row: Int = 0)

/**
 * Signing in with a phone number, from before Clerk, and what the cookie it gives is for: `/auth`, `/roster` and `/admin/users`, all of the organisation
 * named by `PHONE_TENANT_SLUG`. The sunset runbook removes this with the `legacy` package.
 */
fun Route.legacyAuthRoutes(core: CoreServices) {
    val repos = core.repos
    val users = core.phoneUsers
    val attempts = OtpAttemptTracker()

    postJson<LoginRequest>("/auth/login") { request ->
        val member = users.find(request.phone)
        val chatId = member?.legacyTelegramChatId
        if (member == null) throw Invalid(listOf(ProblemError("phone", "User is not allow-listed.", "EX01")))
        if (chatId.isNullOrEmpty()) throw Invalid(listOf(ProblemError("phone", "User is not registered on Telegram.", "EX02")))

        val phone = PhoneNumbers.toStored(request.phone)!!
        val now = core.clock.instant()
        if (repos.phoneSignIn.findLoginCode(phone)?.canBeReplaced(now) == false) return@postJson call.respond(HttpStatusCode.Unauthorized)

        val code = buildString { repeat(6) { append("1234567890"[random.nextInt(10)]) } }
        repos.phoneSignIn.saveLoginCode(LoginCode.issue(code, phone, now))
        log.info("User {} requested for OTP", phone)
        core.telegram.sendMessage(ChatId.of(chatId), "Your login OTP is $code")
        call.respond(HttpStatusCode.NoContent)
    }.respondsNoContent().needsSignIn()

    postJson<VerifyRequest>("/auth/verify") { request ->
        val phone = PhoneNumbers.toStored(request.phone)
        val login = phone?.let { repos.phoneSignIn.findLoginCode(it) }
        if (login == null || login.isExpired(core.clock.instant())) return@postJson call.respond(HttpStatusCode.Unauthorized)

        // Only a few tries at a code, or it could be guessed. Asking for a new code starts again
        if (!attempts.tryStartAttempt(login.phone, login.codeHash)) {
            log.warn("User {} used up the attempts for their OTP", login.phone)
            return@postJson call.respond(HttpStatusCode.Unauthorized)
        }
        if (request.code == null || !login.matches(request.code)) return@postJson call.respond(HttpStatusCode.Unauthorized)
        attempts.reset(login.phone)

        val member = users.find(request.phone) ?: return@postJson call.respond(HttpStatusCode.Unauthorized)
        repos.phoneSignIn.deleteLoginCode(login.phone)
        log.info("User {} verified OTP", login.phone)
        call.sessions.set(BookASpaceSession(listOf(listOf(PHONE_CLAIM, PhoneNumbers.toApi(member.phone)!!)), core.clock.instant().epochSecond))
        call.respond(HttpStatusCode.NoContent)
    }.respondsNoContent().needsSignIn()

    post("/auth/logout") {
        call.sessions.clear<BookASpaceSession>()
        call.respond(HttpStatusCode.NoContent)
    }

    authenticate(AuthProviders.SESSION) {
        get("/auth/me") { call.respond(users.toUser(users.get(call.phone))) }

        get("/roster") {
            val roster = repos.phoneSignIn.roster(users.tenantId()).distinctBy(RosterEntry::phone)
            call.respond(roster.map { RosterResponse(it.teamName, it.name, PhoneNumbers.toApi(it.phone)) })
        }
    }.needsSignIn()

    // These look at the cookie themselves: somebody who isn't signed in, or isn't an admin, is told by an exception, which is a 500
    authenticate(AuthProviders.SESSION, optional = true) {
        get("/admin/users") {
            if (!users.get(call.phone).isAdmin) throw IllegalStateException("You do not have permission to access this resource.")
            call.respond(users.toUsers(users.all()))
        }

        post("/admin/users/{phone}/admin") {
            if (!users.get(call.phone).isAdmin) throw IllegalStateException("You do not have permission to manage admin status.")
            val target = users.get(call.parameters["phone"])
            val changed = target.copy(role = if (target.isAdmin) MemberRole.Member else MemberRole.Admin, updatedAt = core.clock.instant())
            repos.members.save(changed)
            call.respond(users.toUser(changed))
        }.named("AdminUsersPostEndpoint")
    }
}
