package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.IntEnum
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText
import app.bookaspace.fbs.data.intEnum

/**
 * A Google Calendar that a tenant's bookings are copied to, one way: bookings go to the calendar, and
 * changes made in the calendar are not read back. A tenant has at most one.
 *
 * It is connected from the organization settings. A code is written into the calendar and the admin reads
 * it back, so knowing another organization's calendar id is not enough to copy bookings there. Until that
 * code is given, the status is [CalendarConnectionStatus.Pending] and nothing is copied.
 */
data class CalendarConnection(
    val id: UUID,
    val tenantId: UUID,
    /** What Google calls the calendar, which is its email address for all but the primary one. */
    val calendarId: String,
    val status: CalendarConnectionStatus = CalendarConnectionStatus.Active,
    /** Why it stopped, when [status] is [CalendarConnectionStatus.Failed], for whoever runs the tenant to see. */
    val lastError: String? = null,
    /** A hash of the code written into the calendar while [status] is [CalendarConnectionStatus.Pending]. The code itself is not kept. */
    val verificationCodeHash: String? = null,
    /** When the code stops being accepted. */
    val verificationExpiresAt: Instant? = null,
    val createdAt: Instant = Instant.now(),
)

/** In JSON, by the names of its members. */
@Serializable
enum class CalendarConnectionStatus(override val value: Int) : IntEnum {
    /** Bookings are copied to it. */
    Active(1),

    /** Google refused, such as when the calendar isn't shared with the service account any more. Nothing more is sent until it is put right. */
    Failed(2),

    /** Turned off. */
    Disabled(3),

    /** A code was written into the calendar, and the admin has not read it back yet. Nothing is copied. */
    Pending(4),
}

object CalendarConnections : Table("CalendarConnection") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val calendarId = varchar("CalendarId", 256)
    val status = intEnum<CalendarConnectionStatus>("Status")
    val lastError = varchar("LastError", 1000).nullable()
    val verificationCodeHash = varchar("VerificationCodeHash", 64).nullable()
    val verificationExpiresAt = instant("VerificationExpiresAt").nullable()
    val createdAt = instant("CreatedAt")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_CalendarConnection_TenantId", tenantId)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: CalendarConnection) {
        this[CalendarConnections.id] = e.id
        this[CalendarConnections.tenantId] = e.tenantId
        this[CalendarConnections.calendarId] = e.calendarId
        this[CalendarConnections.status] = e.status
        this[CalendarConnections.lastError] = e.lastError
        this[CalendarConnections.verificationCodeHash] = e.verificationCodeHash
        this[CalendarConnections.verificationExpiresAt] = e.verificationExpiresAt
        this[CalendarConnections.createdAt] = e.createdAt
    }

    fun insert(e: CalendarConnection) = insert { it.from(e) }
}

fun ResultRow.toCalendarConnection() =
    CalendarConnection(
        id = this[CalendarConnections.id],
        tenantId = this[CalendarConnections.tenantId],
        calendarId = this[CalendarConnections.calendarId],
        status = this[CalendarConnections.status],
        lastError = this[CalendarConnections.lastError],
        verificationCodeHash = this[CalendarConnections.verificationCodeHash],
        verificationExpiresAt = this[CalendarConnections.verificationExpiresAt],
        createdAt = this[CalendarConnections.createdAt],
    )
