package app.bookaspace.slices

import app.bookaspace.app.CoreServices
import app.bookaspace.bookings.TenantBookings
import app.bookaspace.endpoints.org.bookings.registerOrgBookings
import app.bookaspace.endpoints.org.facilities.bookable.registerFacilitiesBookable
import app.bookaspace.http.Routes
import app.bookaspace.outbox.OutboxHandler

/**
 * The OrgBookings slice: the bookings of an organisation (`/t/{slug}/Bookings`, `/t/{slug}/Facilities/Bookable`) and [TenantBookings], which makes them.
 *
 * Writes the outbox messages in the booking's transaction (`BookingLocks`, `BookingOverlaps`, `BookingRules`, `core.calendarOutbox`, `core.quotas.checkBookings`)
 * and calls `core.outboxSignal.notifyNew()` after it commits.
 */
class OrgBookingsSlice(val core: CoreServices) : Slice() {
    /** The bookings of an organisation, made by its members. */
    val tenantBookings: TenantBookings by lazy { TenantBookings(core.db, core.outboxSignal, core.outbox, core.calendarOutbox, core.metrics, core.clock) }

    override fun routes(r: Routes) {
        registerOrgBookings(r, tenantBookings)
        registerFacilitiesBookable(r)
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList()

    override fun backgroundJobs(): List<BackgroundJob> = emptyList()

    override fun startupChecks(): List<StartupCheck> = emptyList()
}
