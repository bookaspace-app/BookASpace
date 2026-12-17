package app.bookaspace.calendarsync

import app.bookaspace.data.Repositories
import app.bookaspace.data.isDuplicate
import app.bookaspace.http.Refusal
import app.bookaspace.options.GoogleOptions
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.tenancy.AuditLog
import app.bookaspace.tenants.CalendarConnection
import app.bookaspace.tenants.CalendarConnectionStatus
import java.time.Clock
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory

/**
 * Connects a tenant's Google Calendar. The service account writes a code into the calendar, and the
 * connection starts only when an admin types that code back, so one organization cannot point at
 * another's calendar by knowing its id. What is refused is thrown as a [Refusal].
 */
class CalendarConnector(
    private val repos: Repositories,
    private val calendar: GoogleCalendar,
    private val signal: OutboxSignal,
    private val audit: AuditLog,
    private val google: GoogleOptions,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(CalendarConnector::class.java)
    private val tenants = repos.tenants

    suspend fun start(tenantId: UUID, actorMemberId: UUID, calendarIdRequested: String): CalendarConnection {
        val calendarId = calendarIdRequested.trim()
        if (!isCalendarId(calendarId)) {
            throw Refusal(400, "invalid", "The calendar id is the address of the calendar, up to 256 characters, and not primary.", "calendarId")
        }

        val own = tenants.calendarConnection(tenantId)
        if (own != null && own.status == CalendarConnectionStatus.Active) {
            throw alreadyConnected()
        }

        if (tenants.isCalendarTakenByAnother(calendarId, tenantId)) {
            throw Refusal(409, "calendar-taken", "That calendar is already connected to an organization.", "calendarId")
        }

        val code = CalendarVerification.newCode()
        val expires = clock.instant().plus(CalendarVerification.lifetime)
        val eventId = CalendarVerification.eventId(tenantId)
        val previousCalendarId = own?.calendarId

        try {
            writeCode(calendarId, eventId, code)
        } catch (e: GoogleApiException) {
            if (e.isPermanent) {
                log.warn("Google Calendar refused calendar $calendarId for tenant $tenantId", e)
                throw Refusal(400, "calendar-refused", "Google Calendar refused that calendar. Share it with the service account and check the id.", "calendarId")
            }

            log.warn("Google Calendar did not take the check for tenant $tenantId", e)
            throw Refusal(503, "calendar-unavailable", "Google Calendar didn't answer. Try again in a moment.")
        }

        val pending =
            CalendarConnection(
                tenantId = tenantId,
                calendarId = calendarId,
                status = CalendarConnectionStatus.Pending,
                verificationCodeHash = CalendarVerification.hash(code),
                verificationExpiresAt = expires,
                createdAt = own?.createdAt ?: clock.instant(),
            )
        val started =
            try {
                repos.db.transaction {
                    tenants.startCalendarConnection(pending).also {
                        if (it) audit.write(tenantId, actorMemberId, "calendar.started", "Asked to connect a Google Calendar.", "calendar", tenantId)
                    }
                }
            } catch (e: Exception) {
                // A second request connected this organization first. The event it wrote is the one to keep
                if (own == null) {
                    deleteQuietly(calendarId, eventId)
                }

                if (e.isDuplicate()) throw Refusal(409, "calendar-connected", "This organization was connected at the same time. Try again.")
                throw e
            }

        if (!started) {
            deleteQuietly(calendarId, eventId)
            throw alreadyConnected()
        }

        if (previousCalendarId != null && previousCalendarId != calendarId) {
            deleteQuietly(previousCalendarId, eventId)
        }

        return pending
    }

    suspend fun confirm(tenantId: UUID, actorMemberId: UUID, code: String): CalendarConnection {
        val connection = tenants.calendarConnection(tenantId)
        val hash = connection?.verificationCodeHash
        if (connection == null || connection.status != CalendarConnectionStatus.Pending || hash == null) throw noCodeWaiting()

        val expires = connection.verificationExpiresAt
        if (expires == null || expires <= clock.instant() || !CalendarVerification.matches(hash, code)) {
            throw Refusal(400, "code-wrong", "That code is not the one in the calendar, or it has run out. Start again.", "code")
        }

        val confirmed =
            repos.db.transaction {
                tenants.activateCalendarConnection(tenantId, hash).also {
                    if (it) audit.write(tenantId, actorMemberId, "calendar.connected", "Connected a Google Calendar, and bookings are copied to it.", "calendar", tenantId)
                }
            }
        if (!confirmed) throw noCodeWaiting()

        deleteQuietly(connection.calendarId, CalendarVerification.eventId(tenantId))
        try {
            CalendarSyncPlanner.enqueueOutOfDate(repos, signal, tenantId, clock = clock)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log.error("Connected tenant $tenantId's calendar, and queueing the bookings it is missing failed", e)
        }

        return connection.copy(status = CalendarConnectionStatus.Active, lastError = null, verificationCodeHash = null, verificationExpiresAt = null)
    }

    /** Stops copying. Events already on the calendar are left there: they belong to whoever owns the calendar. */
    suspend fun disconnect(tenantId: UUID, actorMemberId: UUID) {
        val connection = tenants.calendarConnection(tenantId) ?: return

        deleteQuietly(connection.calendarId, CalendarVerification.eventId(tenantId))
        repos.db.transaction {
            tenants.deleteCalendarConnection(tenantId)
            audit.write(tenantId, actorMemberId, "calendar.disconnected", "Stopped copying bookings to the Google Calendar.", "calendar", tenantId)
        }
    }

    private fun alreadyConnected() = Refusal(409, "calendar-connected", "This organization already has a calendar. Stop copying to it before connecting another.")

    private fun noCodeWaiting() = Refusal(400, "code-missing", "There is no code waiting. Ask to connect the calendar first.", "code")

    private suspend fun writeCode(calendarId: String, eventId: String, code: String) {
        val start = clock.instant().atOffset(java.time.ZoneOffset.UTC)
        val body =
            buildJsonObject {
                put("id", eventId)
                put("status", "confirmed")
                put("summary", CalendarVerification.SUMMARY_PREFIX + code)
                put("description", "Type this code in the organization settings to connect this calendar. It stops working after a short while.")
                put("start", buildJsonObject { put("dateTime", CalendarBookingSync.rfc3339(start)); put("timeZone", JsonPrimitive("UTC")) })
                put("end", buildJsonObject { put("dateTime", CalendarBookingSync.rfc3339(start.plusMinutes(30))); put("timeZone", JsonPrimitive("UTC")) })
            }

        try {
            calendar.update(calendarId, eventId, body)
            return
        } catch (e: GoogleApiException) {
            if (!e.isNotFoundOrGone) throw e
        }

        try {
            calendar.insert(calendarId, body)
        } catch (e: GoogleApiException) {
            if (!e.isConflict) throw e
            calendar.update(calendarId, eventId, body)
        }
    }

    private suspend fun deleteQuietly(calendarId: String, eventId: String) {
        try {
            calendar.delete(calendarId, eventId)
        } catch (e: GoogleApiException) {
            if (e.isNotFoundOrGone) return
            log.warn("The check event on calendar $calendarId could not be removed", e)
        }
    }

    /** The address an admin shares the calendar with. Missing when the credential is not a service account. */
    fun serviceAccountEmail(): String? = serviceAccountEmail(google)

    companion object {
        /** The address an admin shares the calendar with, from the credential. Missing when it is not a service account. */
        fun serviceAccountEmail(google: GoogleOptions): String? =
            try {
                val json = String(Base64.getDecoder().decode(google.serviceAccountJsonCredential), Charsets.UTF_8)
                val email = Json.parseToJsonElement(json).jsonObject["client_email"] as? JsonPrimitive
                if (email != null && email.isString) email.contentOrNull else null
            } catch (_: IllegalArgumentException) {
                // Not base64, or not JSON
                null
            }

        /** Whether it is the address of a calendar: up to 256 characters, no white space, `/`, `?` or `#`, and not `primary`. */
        fun isCalendarId(calendarId: String): Boolean =
            calendarId.length in 1..256 &&
                calendarId.all { !it.isWhitespace() && it != '/' && it != '?' && it != '#' } &&
                !calendarId.equals("primary", ignoreCase = true)
    }
}
