package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.bookings.BookingService
import app.bookaspace.fbs.bookings.DatabaseBookingService
import app.bookaspace.fbs.endpoints.admin.bookings.registerAdminBookings
import app.bookaspace.fbs.endpoints.booking.registerBooking
import app.bookaspace.fbs.eventhandlers.BookingCreatedEventHandler
import app.bookaspace.fbs.eventhandlers.BookingDeletedEventHandler
import app.bookaspace.fbs.eventhandlers.BookingUpdatedEventHandler
import app.bookaspace.fbs.events.BackgroundPublisher
import app.bookaspace.fbs.events.BookingCreatedEvent
import app.bookaspace.fbs.events.BookingDeletedEvent
import app.bookaspace.fbs.events.BookingUpdatedEvent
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
    /** The booking service, as [app.bookaspace.fbs.bookings.BookingService]. Other slices (LegacyAuth's `Facility/TimeSlots`) use it. */
    val bookingService: BookingService by lazy {
        DatabaseBookingService(core.db, core.defaultTenant, core.outboxSignal, core.outbox, core.calendarOutbox, core.metrics, core.clock)
    }

    /** Publishes the events, one at a time in the background. The application has them turned off (`EventOptions`), so it publishes nothing. */
    val publisher: BackgroundPublisher by lazy {
        BackgroundPublisher(
            core.eventOptions,
            listOf(
                BookingCreatedEvent::class to BookingCreatedEventHandler(core.userRepository, core.telegram),
                BookingUpdatedEvent::class to BookingUpdatedEventHandler(core.userRepository, core.telegram),
                BookingDeletedEvent::class to BookingDeletedEventHandler(core.userRepository, core.telegram),
            ),
        )
    }

    override fun routes(r: Routes) {
        registerBooking(r, core)
        registerAdminBookings(r)
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList()

    override fun backgroundJobs(): List<BackgroundJob> = listOf(publisher.job())

    override fun startupChecks(): List<StartupCheck> = emptyList()
}
