package app.bookaspace.fbs.notifications

import app.bookaspace.fbs.bookings.BookingService
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.testing.TestTenant
import app.bookaspace.fbs.testing.bookingServiceFor

/** Makes the booking service for a tenant, on the given database. */
internal object BookingServices {
    fun forTenant(tenant: TestTenant, db: Database): BookingService = tenant.bookingServiceFor(db, OutboxSignal())
}
