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
 * The LegacyBookings slice: bookings of the tenant the phone number sign-in belongs to (`/Booking`, `/Admin/Bookings`), [DatabaseBookingService], and the
 * booking events, which are turned off in the application (`core.eventOptions.enabled` is false).
 *
 * The booking service is [bookingService]; the LegacyAuth slice's `Facility/TimeSlots` calls that property.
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
