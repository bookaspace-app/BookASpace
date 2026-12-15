package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.IntEnum
import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable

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

object CalendarConnections : Table<CalendarConnection>("CalendarConnection") {
    val id = uuid("Id", CalendarConnection::id).primaryKey()
    val tenantId = uuid("TenantId", CalendarConnection::tenantId)
    val calendarId = string("CalendarId", 256, CalendarConnection::calendarId)
    val status = intEnum("Status", CalendarConnection::status)
    val lastError = stringOrNull("LastError", 1000, CalendarConnection::lastError)
    val verificationCodeHash = stringOrNull("VerificationCodeHash", 64, CalendarConnection::verificationCodeHash)
    val verificationExpiresAt = instantOrNull("VerificationExpiresAt", get = CalendarConnection::verificationExpiresAt)
    val createdAt = instant("CreatedAt", get = CalendarConnection::createdAt)

    init {
        uniqueIndex("UX_CalendarConnection_TenantId", tenantId)
    }

    override fun read(row: Row) =
        CalendarConnection(
            id = row[id],
            tenantId = row[tenantId],
            calendarId = row[calendarId],
            status = row[status],
            lastError = row[lastError],
            verificationCodeHash = row[verificationCodeHash],
            verificationExpiresAt = row[verificationExpiresAt],
            createdAt = row[createdAt],
        )
}
