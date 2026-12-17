package app.bookaspace.testing

import app.bookaspace.bookings.DatabaseBookingService
import app.bookaspace.data.Database
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.telemetry.FbsMetrics

/** The booking service over [db], which is a client of its own (see [TestTenant.newClient]), for this tenant (`TestTenant.BookingServiceFor`). */
fun TestTenant.bookingServiceFor(db: Database, signal: OutboxSignal = OutboxSignal()): DatabaseBookingService {
    val writer = OutboxWriter(db)
    return DatabaseBookingService(db, defaultTenantFor(db), signal, writer, CalendarOutbox(db, writer), FbsMetrics.noop())
}
