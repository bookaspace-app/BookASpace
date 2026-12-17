package app.bookaspace.fbs.calendarsync

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.CalendarConnection
import app.bookaspace.fbs.data.entities.CalendarConnectionStatus
import app.bookaspace.fbs.data.legacy.CalendarConnections
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.options.GoogleOptions
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.tenancy.AuditLog
import java.time.Clock
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory

/**
 * Why a calendar was not connected, for the endpoint to send back.
 *
 * @property field The request field it is about, `calendarId` or `code`, or none.
 */
class CalendarRefusal(val status: Int, val message: String, val code: String, val field: String?)

/** A connection, or why it was refused. */
class CalendarAttempt(val connection: CalendarConnection?, val refusal: CalendarRefusal?)

/**
 * Connects a tenant's Google Calendar. The service account writes a code into the calendar, and the
 * connection starts only when an admin types that code back, so one organization cannot point at
 * another's calendar by knowing its id.
 */
class CalendarConnector(
    private val db: Database,
    private val calendar: GoogleCalendar,
    private val signal: OutboxSignal,
    private val audit: AuditLog,
    private val google: GoogleOptions,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(CalendarConnector::class.java)

    suspend fun describe(tenantId: UUID): Pair<CalendarConnection?, String?> {
        val connection = db.selectOne(CalendarConnections, "WHERE TenantId = ?", tenantId)
        return connection to serviceAccountEmail()
    }

    suspend fun start(tenantId: UUID, actorMemberId: UUID, calendarIdRequested: String): CalendarAttempt {
        val calendarId = calendarIdRequested.trim()
        if (!isCalendarId(calendarId)) {
            return refuse(400, "The calendar id is the address of the calendar, up to 256 characters, and not primary.", "invalid", "calendarId")
        }

        val own = db.selectOne(CalendarConnections, "WHERE TenantId = ?", tenantId)
        if (own != null && own.status == CalendarConnectionStatus.Active) {
            return refuse(409, "This organization already has a calendar. Stop copying to it before connecting another.", "calendar-connected")
        }

        if (db.exists("SELECT 1 FROM CalendarConnection WHERE CalendarId = ? AND TenantId <> ? LIMIT 1", calendarId, tenantId)) {
            return refuse(409, "That calendar is already connected to an organization.", "calendar-taken", "calendarId")
        }

        val code = CalendarVerification.newCode()
        val hash = CalendarVerification.hash(code)
        val expires = clock.instant().plus(CalendarVerification.lifetime)
        val eventId = CalendarVerification.eventId(tenantId)
        val previousCalendarId = own?.calendarId

        try {
            writeCode(calendarId, eventId, code)
        } catch (e: GoogleApiException) {
            if (e.isPermanent) {
                log.warn("Google Calendar refused calendar $calendarId for tenant $tenantId", e)
                return refuse(400, "Google Calendar refused that calendar. Share it with the service account and check the id.", "calendar-refused", "calendarId")
            }

            log.warn("Google Calendar did not take the check for tenant $tenantId", e)
            return refuse(503, "Google Calendar didn't answer. Try again in a moment.", "calendar-unavailable")
        }

        val id = own?.id ?: UUID.randomUUID()
        val createdAt = own?.createdAt ?: clock.instant()
        try {
            val refused =
                db.legacyTransaction {
                    if (own == null) {
                        db.insert(
                            CalendarConnections,
                            CalendarConnection(
                                id = id,
                                tenantId = tenantId,
                                calendarId = calendarId,
                                status = CalendarConnectionStatus.Pending,
                                verificationCodeHash = hash,
                                verificationExpiresAt = expires,
                                createdAt = createdAt,
                            ),
                        )
                    } else {
                        val updated =
                            db.execute(
                                "UPDATE CalendarConnection SET CalendarId = ?, Status = ?, LastError = NULL, VerificationCodeHash = ?, VerificationExpiresAt = ? " +
                                    "WHERE Id = ? AND TenantId = ? AND Status <> ?",
                                calendarId,
                                CalendarConnectionStatus.Pending,
                                hash,
                                expires,
                                id,
                                tenantId,
                                CalendarConnectionStatus.Active,
                            )
                        if (updated == 0) return@legacyTransaction true
                    }

                    audit.write(tenantId, actorMemberId, "calendar.started", "Asked to connect a Google Calendar.", "calendar", id)
                    false
                }

            if (refused) {
                deleteQuietly(calendarId, eventId)
                return refuse(409, "This organization already has a calendar. Stop copying to it before connecting another.", "calendar-connected")
            }
        } catch (e: Exception) {
            // A second request connected this organization first. The event it wrote is the one to keep
            if (own == null) {
                deleteQuietly(calendarId, eventId)
            }

            if (e.isDuplicate()) {
                return refuse(409, "This organization was connected at the same time. Try again.", "calendar-connected")
            }

            throw e
        }

        if (previousCalendarId != null && previousCalendarId != calendarId) {
            deleteQuietly(previousCalendarId, eventId)
        }

        return CalendarAttempt(
            CalendarConnection(
                id = id,
                tenantId = tenantId,
                calendarId = calendarId,
                status = CalendarConnectionStatus.Pending,
                verificationExpiresAt = expires,
                createdAt = createdAt,
            ),
            null,
        )
    }

    suspend fun confirm(tenantId: UUID, actorMemberId: UUID, code: String): CalendarAttempt {
        val connection = db.selectOne(CalendarConnections, "WHERE TenantId = ?", tenantId)
        if (connection == null || connection.status != CalendarConnectionStatus.Pending) {
            return refuse(400, "There is no code waiting. Ask to connect the calendar first.", "code-missing", "code")
        }

        val expires = connection.verificationExpiresAt
        if (expires == null || expires <= clock.instant() || !CalendarVerification.matches(connection.verificationCodeHash, code)) {
            return refuse(400, "That code is not the one in the calendar, or it has run out. Start again.", "code-wrong", "code")
        }

        val id = connection.id
        val hash = connection.verificationCodeHash
        val confirmed =
            db.legacyTransaction {
                val updated =
                    db.execute(
                        "UPDATE CalendarConnection SET Status = ?, LastError = NULL, VerificationCodeHash = NULL, VerificationExpiresAt = NULL " +
                            "WHERE Id = ? AND TenantId = ? AND Status = ? AND VerificationCodeHash = ?",
                        CalendarConnectionStatus.Active,
                        id,
                        tenantId,
                        CalendarConnectionStatus.Pending,
                        hash,
                    )
                if (updated == 0) return@legacyTransaction false

                audit.write(tenantId, actorMemberId, "calendar.connected", "Connected a Google Calendar, and bookings are copied to it.", "calendar", id)
                true
            }

        if (!confirmed) {
            return refuse(400, "There is no code waiting. Ask to connect the calendar first.", "code-missing", "code")
        }

        deleteQuietly(connection.calendarId, CalendarVerification.eventId(tenantId))
        try {
            CalendarSyncPlanner.enqueueOutOfDate(db, signal, tenantId, clock = clock)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.error("Connected tenant $tenantId's calendar, and queueing the bookings it is missing failed", e)
        }

        return CalendarAttempt(
            connection.copy(status = CalendarConnectionStatus.Active, lastError = null, verificationCodeHash = null, verificationExpiresAt = null),
            null,
        )
    }

    /** Stops copying. Events already on the calendar are left there: they belong to whoever owns the calendar. */
    suspend fun disconnect(tenantId: UUID, actorMemberId: UUID) {
        val connection = db.selectOne(CalendarConnections, "WHERE TenantId = ?", tenantId) ?: return

        deleteQuietly(connection.calendarId, CalendarVerification.eventId(tenantId))
        db.legacyTransaction {
            db.execute("DELETE FROM CalendarConnection WHERE Id = ? AND TenantId = ?", connection.id, tenantId)
            audit.write(tenantId, actorMemberId, "calendar.disconnected", "Stopped copying bookings to the Google Calendar.", "calendar", connection.id)
        }
    }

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

    private fun isCalendarId(calendarId: String): Boolean = Companion.isCalendarId(calendarId)

    private fun refuse(status: Int, message: String, code: String, field: String? = null) = CalendarAttempt(null, CalendarRefusal(status, message, code, field))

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
