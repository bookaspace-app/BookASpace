package app.bookaspace.fbs.testing

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode

/**
 * In-memory stand-in for the Google Calendar REST API, which bookings are copied to: it is the engine of the application's Google client.
 *
 * PLACEHOLDER for the Calendar slice. The C# `FakeGoogle` (`Fbs.WebApi.Tests/Fakes/FakeGoogle.cs`) holds calendars of events, `FailingCalendars`,
 * `ForbiddenCalendars`, `RateLimitedCalendars`, `Latency`, `Requests`, `Events(calendarId)`, `AddBooking`, `RemoveEvent` and answers
 * `/calendar/v3/calendars/{id}/events[/{eventId}]`. The Calendar slice agent ports all of it here, behind the same [engine] (the factories already hand it to the
 * application as `AppOverrides.googleEngine`, and expose the instance as `factory.google`). Until then every request is answered `501 Not Implemented`.
 */
class FakeGoogle {
    /** Every request the application has made, oldest first, as `METHOD path`. */
    val requests = java.util.concurrent.ConcurrentLinkedQueue<String>()

    val engine: HttpClientEngine = MockEngine { request ->
        requests.add("${request.method.value} ${request.url.encodedPath}")
        respond("", HttpStatusCode.NotImplemented)
    }

    /** The events in the calendar. Nothing is kept until the Calendar slice ports this. */
    fun events(calendarId: String): List<kotlinx.serialization.json.JsonObject> = emptyList()

    companion object {
        const val MAIN_CALENDAR = "main-calendar"
        const val CARBON_COPY_CALENDAR = "carbon-copy-calendar"
    }
}
