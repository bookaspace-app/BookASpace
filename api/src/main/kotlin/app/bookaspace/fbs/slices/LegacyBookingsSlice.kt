package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.bookings.BookingService
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

/**
 * The LegacyBookings slice: a stub, for the agent that ports it to fill in. This file is the only one of the foundation that the slice edits.
 *
 * It owns: `Bookings/DatabaseBookingService.cs`, `Endpoints/Booking/…`, `Endpoints/Admin/Bookings/…`, `Events/BackgroundPublisher.cs`, `EventHandlers/…`, with their tests (`DatabaseBookingServiceTests`, `BookingTests`, ...).
 *
 * The foundation has `BookingService` (the C# `IBookingService`), `BookingLocks`, `BookingOverlaps`, `BookingRules`, the outbox payloads (`TelegramBookingPayload`,
 * `CalendarOutbox` via `core.calendarOutbox`) and the event types (`events.*`, `EventOptions`). Implement `DatabaseBookingService` in a file of its own and return it from
 * [bookingService]; the LegacyAuth slice's `Facility/TimeSlots` calls that property. The events are turned off in the application (`core.eventOptions.enabled` is false).
 *
 * Put the slice's endpoints, services, handlers and jobs in files of their own (packages after the C# namespaces, in lower case), and only
 * register them below. Everything here is called already: nothing else has to be wired.
 */
class LegacyBookingsSlice(val core: CoreServices) : Slice() {
    /** The booking service, as [app.bookaspace.fbs.bookings.BookingService]. Other slices (LegacyAuth's `Facility/TimeSlots`) use it: replace the `TODO`. */
    val bookingService: BookingService
        get() = TODO("LegacyBookings slice: DatabaseBookingService")

    override fun routes(r: Routes) {
        // TODO(LegacyBookings): register the endpoints, by who may call them:
        //   r.anonymous { post<Request>("/Path", validator) { ... } }
        //   r.cookie(claim = "Phone") { get("/Path") { ... } }
        //   r.clerk { get("/Path") { ... } }
        //   r.tenant { get("/Path") { ... }; admin { post<Request>("/Path", validator) { ... } } }
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList() // TODO(LegacyBookings): the handlers of this slice's message types, if any

    override fun backgroundJobs(): List<BackgroundJob> = emptyList() // TODO(LegacyBookings): BackgroundJob("name") { ... } for what runs for as long as the application does

    override fun startupChecks(): List<StartupCheck> = emptyList() // TODO(LegacyBookings): what has to hold before requests are served
}
