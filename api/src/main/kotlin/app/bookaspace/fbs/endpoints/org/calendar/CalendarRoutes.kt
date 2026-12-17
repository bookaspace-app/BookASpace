package app.bookaspace.fbs.endpoints.org.calendar

import app.bookaspace.fbs.calendarsync.CalendarAttempt
import app.bookaspace.fbs.calendarsync.CalendarConnector
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator

/**
 * The organisation's Google Calendar, `/t/{slug}/Calendar`, for its admins: what it has and the account a calendar has to be shared with, asking to
 * copy bookings to a calendar (a code is written into it), giving the code back to start copying, and stopping.
 */
fun registerOrgCalendar(r: Routes, connector: CalendarConnector) {
    val postValidator =
        validator<PostRequest> {
            ruleFor("calendarId", { it.calendarId }) {
                must { CalendarConnector.isCalendarId(it.trim()) }.withMessage("The calendar id is the address of the calendar, up to 256 characters, and not primary.")
            }
        }
    val confirmValidator =
        validator<ConfirmRequest> {
            ruleFor("code", { it.code }) { must { it.trim().length in 1..32 }.withMessage("Type the code from the calendar.") }
        }

    r.tenant {
        admin {
            get("/Calendar") { describe(connector) }
            post<PostRequest>("/Calendar", postValidator) { start(connector) }
            post<ConfirmRequest>("/Calendar/Confirm", confirmValidator) { confirm(connector) }
            delete("/Calendar") { disconnect(connector) }
        }
    }
}

/** The organization's Google Calendar, if it has one, and the account a calendar has to be shared with. */
private suspend fun EndpointContext<NoRequest>.describe(connector: CalendarConnector) {
    val (connection, email) = connector.describe(tenant.id)
    sendOk(CalendarResponse.from(connection, email))
}

/**
 * Asks to copy bookings to a calendar. A code is written into it, and copying starts when that code is given
 * back. The code is not in the answer: it has to be read from the calendar.
 */
private suspend fun EndpointContext<PostRequest>.start(connector: CalendarConnector) {
    val attempt = connector.start(tenant.id, member.id, req.calendarId)
    answer(connector, attempt, "calendarId") { addError(PostRequest::calendarId, it.message, it.code) }
}

/** Starts copying, once the code written into the calendar is given back. */
private suspend fun EndpointContext<ConfirmRequest>.confirm(connector: CalendarConnector) {
    val attempt = connector.confirm(tenant.id, member.id, req.code)
    answer(connector, attempt, "code") { addError(ConfirmRequest::code, it.message, it.code) }
}

private suspend fun <R : Any> EndpointContext<R>.answer(
    connector: CalendarConnector,
    attempt: CalendarAttempt,
    field: String,
    addFieldError: EndpointContext<R>.(app.bookaspace.fbs.calendarsync.CalendarRefusal) -> Unit,
) {
    val refusal = attempt.refusal
    if (refusal != null) {
        if (refusal.field == field) addFieldError(refusal) else addError(refusal.message, refusal.code)
        return sendErrors(refusal.status)
    }

    sendOk(CalendarResponse.from(attempt.connection, connector.serviceAccountEmail()))
}

/** Stops copying bookings to the calendar. Events already there are left. */
private suspend fun EndpointContext<NoRequest>.disconnect(connector: CalendarConnector) {
    connector.disconnect(tenant.id, member.id)
    sendNoContent()
}

/**
 * The Calendar slice's Ktor routes: `/t/{slug}/Calendar`, written with `tenantRoutes(core) { ... }`. Empty until the slice is converted: until then the endpoints above are
 * served by the old router (`slices/CalendarSlice.kt`); when one is written here, take it out of that. See "New core: how to convert a slice".
 */
@Suppress("UNUSED_PARAMETER")
fun io.ktor.server.routing.Route.calendarRoutes(core: app.bookaspace.fbs.app.CoreServices) {
}
