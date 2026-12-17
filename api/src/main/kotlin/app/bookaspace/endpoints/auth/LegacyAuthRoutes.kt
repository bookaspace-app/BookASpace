@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.endpoints.auth

import app.bookaspace.app.CoreServices
import app.bookaspace.auth.AuthProviders
import app.bookaspace.auth.BookASpaceSession
import app.bookaspace.auth.Principal
import app.bookaspace.data.PhoneNumbers
import app.bookaspace.http.Invalid
import app.bookaspace.http.ValidationFailure
import app.bookaspace.http.postJson
import app.bookaspace.json.DateTimeOffsets
import app.bookaspace.json.InstantSerializer
import app.bookaspace.json.UuidSerializer
import app.bookaspace.legacy.LoginCode
import app.bookaspace.legacy.PhoneUser
import app.bookaspace.legacy.RosterEntry
import app.bookaspace.members.MemberRole
import app.bookaspace.telegram.ChatId
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.sessions.clear
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("app.bookaspace.endpoints.auth")
private val random = SecureRandom()

@Serializable
class LoginRequest(val phone: String? = null)

@Serializable
class VerifyRequest(val phone: String? = null, val code: String? = null)

@Serializable
class FacilityResponse(val name: String, val group: String?, val scope: List<String>)

@Serializable
class RosterResponse(val teamName: String?, val name: String, val phone: String?, val row: Int = 0)

@Serializable
class SlotBookingResponse(
    val id: UUID,
    val facilityName: String,
    val title: String,
    val description: String?,
    val contactName: String?,
    val contactPhone: String?,
    val startDateTime: Instant,
    val endDateTime: Instant,
    val user: PhoneUser?,
)

@Serializable
class TimeSlotResponse(val startDateTime: Instant, val endDateTime: Instant, val booking: SlotBookingResponse?)

/**
 * Signing in with a phone number, from before Clerk, and what the cookie it gives is for: `/Auth`, `/Facility`, `/Roster` and `/Admin/Users`, all of the organisation
 * named by `Storage:TenantSlug`. The sunset runbook removes this with the `legacy` package.
 */
fun Route.legacyAuthRoutes(core: CoreServices) {
    val repos = core.repos
    val users = core.phoneUsers
    val attempts = OtpAttemptTracker()

    fun ApplicationCall.phone(): String? = principal<Principal>()?.claim("Phone")

    postJson<LoginRequest>("/Auth/Login") { request ->
        val member = users.find(request.phone)
        val chatId = member?.legacyTelegramChatId
        if (member == null) throw Invalid(listOf(ValidationFailure("phone", "User is not allow-listed.", "EX01")))
        if (chatId.isNullOrEmpty()) throw Invalid(listOf(ValidationFailure("phone", "User is not registered on Telegram.", "EX02")))

        val phone = PhoneNumbers.toStored(request.phone)!!
        val now = core.clock.instant()
        if (repos.phoneSignIn.findLoginCode(phone)?.canBeReplaced(now) == false) return@postJson call.respond(HttpStatusCode.Unauthorized)

        val code = buildString { repeat(6) { append("1234567890"[random.nextInt(10)]) } }
        repos.phoneSignIn.saveLoginCode(LoginCode.issue(code, phone, now))
        log.info("User {} requested for OTP", phone)
        core.telegram.sendMessage(ChatId.of(chatId), "Your login OTP is $code")
        call.respond(HttpStatusCode.NoContent)
    }

    postJson<VerifyRequest>("/Auth/Verify") { request ->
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
        call.sessions.set(BookASpaceSession(listOf(listOf("Phone", PhoneNumbers.toApi(member.phone)!!)), core.clock.instant().epochSecond))
        call.respond(HttpStatusCode.NoContent)
    }

    post("/Auth/Logout") {
        call.sessions.clear<BookASpaceSession>()
        call.respond(HttpStatusCode.NoContent)
    }

    authenticate(AuthProviders.SESSION) {
        get("/Auth/Me") { call.respond(users.toUser(users.get(call.phone()))) }

        get("/Facility") {
            val member = users.get(call.phone())
            val tenantId = users.tenantId()
            if (member.teamId == null) throw IllegalStateException("User needs to have a team in order to retrieve facility list.")
            val teams = repos.tenants.teams(tenantId).associate { it.id to it.name }
            val facilities = repos.facilities.ofTenant(tenantId).filter { it.isBookableBy(member.teamId) }
            call.respond(facilities.map { FacilityResponse(it.name, it.category, scopeOf(it.isAvailableToAll, it.teamIds.mapNotNull(teams::get))) })
        }

        get("/Facility/{name}/TimeSlots") {
            val start = call.time("startTime")
            val end = call.time("endTime")
            if (start >= end || start.minute % 30 != 0 || end.minute % 30 != 0) {
                throw IllegalStateException("Either the start time is greater than end time, or the time values provided are not in the correct intervals.")
            }

            val tenantId = users.tenantId()
            val facility = repos.facilities.findByName(tenantId, call.parameters["name"].orEmpty()) ?: throw NoSuchElementException("Sequence contains no matching element")
            val bookings = repos.bookings.between(tenantId, start.toInstant(), end.toInstant(), facility.id)
            val active = users.all()
            val userOf = active.map { it.id }.zip(users.toUsers(active)).toMap()
            val slotBookings = bookings.map { b ->
                b to SlotBookingResponse(b.id, facility.name, b.title, b.description, b.contactName, b.contactPhone, b.startsAt, b.endsAt, userOf[b.bookedByMemberId])
            }

            val slots = mutableListOf<TimeSlotResponse>()
            var current = start
            do {
                val slotStart = current.toInstant()
                current = current.plusMinutes(30)
                val slotEnd = current.toInstant()
                val inSlot = slotBookings.filter { (b, _) -> b.startsAt < slotEnd && b.endsAt > slotStart }
                if (inSlot.size > 1) throw IllegalStateException("Sequence contains more than one matching element")
                slots += TimeSlotResponse(slotStart, slotEnd, inSlot.firstOrNull()?.second)
            } while (currentCoroutineContext().isActive && current < end)
            call.respond(slots)
        }

        get("/Roster") {
            val roster = repos.phoneSignIn.roster(users.tenantId()).distinctBy(RosterEntry::phone)
            call.respond(roster.map { RosterResponse(it.teamName, it.name, PhoneNumbers.toApi(it.phone)) })
        }
    }

    // These look at the cookie themselves: somebody who isn't signed in, or isn't an admin, is told by an exception, which is a 500, as it always was
    authenticate(AuthProviders.SESSION, optional = true) {
        get("/Admin/Users") {
            if (!users.get(call.phone()).isAdmin) throw IllegalStateException("You do not have permission to access this resource.")
            call.respond(users.toUsers(users.all()))
        }

        post("/Admin/Users/{phone}/Admin") {
            if (!users.get(call.phone()).isAdmin) throw IllegalStateException("You do not have permission to manage admin status.")
            val target = users.get(call.parameters["phone"])
            val changed = target.copy(role = if (target.isAdmin) MemberRole.Member else MemberRole.Admin, updatedAt = core.clock.instant())
            repos.members.save(changed)
            call.respond(users.toUser(changed))
        }
    }
}

private fun scopeOf(isAvailableToAll: Boolean, teamNames: List<String>): List<String> = if (isAvailableToAll) listOf("All") else teamNames.sorted()

private fun ApplicationCall.time(name: String) =
    request.queryParameters[name]?.let(DateTimeOffsets::parseLenient)
        ?: throw Invalid(listOf(ValidationFailure(name, "'$name' must be a date and time.")))
