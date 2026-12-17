package app.bookaspace.notifications

import app.bookaspace.bookings.BookingService
import app.bookaspace.data.Database
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.testing.TestTenant
import app.bookaspace.testing.bookingServiceFor

/** Makes the booking service for a tenant, on the given database. */
internal object BookingServices {
    fun forTenant(tenant: TestTenant, db: Database): BookingService = tenant.bookingServiceFor(db, OutboxSignal())
}
