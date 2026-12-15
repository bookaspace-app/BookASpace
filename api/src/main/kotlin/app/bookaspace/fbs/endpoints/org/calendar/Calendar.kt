@file:UseSerializers(InstantSerializer::class)

package app.bookaspace.fbs.endpoints.org.calendar

import app.bookaspace.fbs.data.entities.CalendarConnection
import app.bookaspace.fbs.data.entities.CalendarConnectionStatus
import app.bookaspace.fbs.json.InstantSerializer
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class CalendarResponse(
    val status: CalendarLinkStatus = CalendarLinkStatus.None,
    /** What Google calls the calendar. None until one is asked for. */
    val calendarId: String? = null,
    /** Why copying stopped, when [status] is [CalendarLinkStatus.Failed]. */
    val lastError: String? = null,
    /** When the code in the calendar stops being accepted, while it is waiting. */
    val verificationExpiresAt: Instant? = null,
    /** The account the calendar has to be shared with. Missing when this app has no service account to name. */
    val serviceAccountEmail: String? = null,
) {
    companion object {
        fun from(connection: CalendarConnection?, serviceAccountEmail: String?) =
            CalendarResponse(
                status =
                    when (connection?.status) {
                        CalendarConnectionStatus.Pending -> CalendarLinkStatus.Pending
                        CalendarConnectionStatus.Active -> CalendarLinkStatus.Active
                        CalendarConnectionStatus.Failed -> CalendarLinkStatus.Failed
                        CalendarConnectionStatus.Disabled -> CalendarLinkStatus.Disabled
                        null -> CalendarLinkStatus.None
                    },
                calendarId = connection?.calendarId,
                lastError = if (connection?.status == CalendarConnectionStatus.Failed) connection.lastError else null,
                verificationExpiresAt = if (connection?.status == CalendarConnectionStatus.Pending) connection.verificationExpiresAt else null,
                serviceAccountEmail = serviceAccountEmail,
            )
    }
}

/** In JSON, by the names of its members. */
@Serializable
enum class CalendarLinkStatus {
    None,
    Pending,
    Active,
    Failed,
    Disabled,
}

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Calendar.Post.Request")
class PostRequest(
    /** The calendar's id, as Google shows it under the calendar's settings. */
    var calendarId: String = "",
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Calendar.Confirm.Post.Request")
class ConfirmRequest(
    /** The code written into the calendar. */
    var code: String = "",
)
