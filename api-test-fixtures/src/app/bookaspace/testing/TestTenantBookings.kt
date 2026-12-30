package app.bookaspace.testing

import app.bookaspace.bookings.BookingDetails
import app.bookaspace.bookings.NewSlot
import app.bookaspace.bookings.TenantBookings
import app.bookaspace.bookings.TenantCreateResult
import app.bookaspace.bookings.TenantUpdateResult
import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.members.Member
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.telemetry.BookASpaceMetrics
import java.time.OffsetDateTime
import java.util.UUID

/** The booking engine over [db], which is a client of its own (see [TestTenant.newClient]) so that what runs together does so on separate connections. */
fun bookingsOver(db: Database, signal: OutboxSignal = OutboxSignal(), metrics: BookASpaceMetrics = BookASpaceMetrics.noop()): TenantBookings {
    val repos = Repositories(db)
    val writer = OutboxWriter(repos)
    return TenantBookings(repos, signal, writer, CalendarOutbox(repos, writer), metrics)
}

/** Where and when a booking is made, by the facility's name. */
class Slot(val facility: String, val start: OffsetDateTime, val end: OffsetDateTime)

/**
 * Makes, changes and cancels bookings of a [TestTenant] as somebody who is a member, by the phone number they have there (with a plus), for tests of what
 * follows a booking, such as the messages it writes.
 */
class TestBookings(private val tenant: TestTenant, val engine: TenantBookings) {
    private val details = BookingDetails(TITLE, "Bring water", "Sam Contact", "6598765432")

    private suspend fun member(phone: String): Member = tenant.repos.members.findByPhone(tenant.tenantId, "+$phone")!!

    suspend fun create(phone: String, vararg slots: Slot): TenantCreateResult =
        engine.create(
            tenant.tenantId,
            member(phone),
            details,
            slots.map { NewSlot(tenant.repos.facilities.findByName(tenant.tenantId, it.facility)!!.id, it.start.toInstant(), it.end.toInstant()) },
        )

    suspend fun update(id: UUID, phone: String, title: String = TITLE, start: OffsetDateTime? = null, end: OffsetDateTime? = null): TenantUpdateResult =
        engine.update(tenant.tenantId, member(phone), id, details.copy(title = title), start?.toInstant(), end?.toInstant())

    suspend fun cancel(id: UUID, phone: String): Boolean = engine.cancel(tenant.tenantId, member(phone), id)

    private companion object {
        const val TITLE = "Team training"
    }
}

/** The booking engine over [db], made for this tenant's people. */
fun TestTenant.bookings(db: Database, signal: OutboxSignal = OutboxSignal(), metrics: BookASpaceMetrics = BookASpaceMetrics.noop()): TestBookings =
    TestBookings(this, bookingsOver(db, signal, metrics))
