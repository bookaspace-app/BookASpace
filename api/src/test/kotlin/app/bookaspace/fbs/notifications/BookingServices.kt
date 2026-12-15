package app.bookaspace.fbs.notifications

import app.bookaspace.fbs.bookings.BookingService
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.testing.TestTenant

/**
 * Makes the booking service for a tenant, which the LegacyBookings slice adds to the test fixtures as `TestTenant.bookingServiceFor(db, signal)` when it
 * ports `DatabaseBookingService`. Until the two are merged there is no service to make, so this looks for that function: with it, the tests that book
 * through the service run as they are, and without it they fail saying what they are waiting for.
 */
internal object BookingServices {
    fun forTenant(tenant: TestTenant, db: Database): BookingService {
        val method =
            TestTenant::class.java.methods.firstOrNull { it.name == "bookingServiceFor" && it.parameterCount == 2 && it.parameterTypes[0] == Database::class.java }
                ?: throw NotImplementedError("Waiting for the LegacyBookings slice: TestTenant.bookingServiceFor(db, signal)")
        return method.invoke(tenant, db, OutboxSignal()) as BookingService
    }
}
