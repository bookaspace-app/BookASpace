package app.bookaspace.fbs.testing

import app.bookaspace.fbs.bookings.DatabaseBookingService
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.outbox.CalendarOutbox
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.outbox.OutboxWriter
import app.bookaspace.fbs.telemetry.FbsMetrics

/** The booking service over [db], which is a client of its own (see [TestTenant.newClient]), for this tenant (`TestTenant.BookingServiceFor`). */
fun TestTenant.bookingServiceFor(db: Database, signal: OutboxSignal = OutboxSignal()): DatabaseBookingService {
    val writer = OutboxWriter(db)
    return DatabaseBookingService(db, defaultTenantFor(db), signal, writer, CalendarOutbox(db, writer), FbsMetrics.noop())
}
