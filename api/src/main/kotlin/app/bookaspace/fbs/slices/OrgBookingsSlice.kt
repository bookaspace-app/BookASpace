package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.bookings.TenantBookings
import app.bookaspace.fbs.endpoints.org.bookings.registerOrgBookings
import app.bookaspace.fbs.endpoints.org.facilities.bookable.registerFacilitiesBookable
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

/**
 * The OrgBookings slice: a stub, for the agent that ports it to fill in. This file is the only one of the foundation that the slice edits.
 *
 * It owns: `Bookings/TenantBookings.cs`, `Endpoints/Org/Bookings/…`, `Endpoints/Org/Facilities/Bookable/…`, with their tests (`TenantBookingsTests` and the like).
 *
 * The foundation has `BookingLocks`, `BookingOverlaps`, `BookingRules`, `TelegramBookingPayload`, `core.calendarOutbox`, `core.quotas.checkBookings` and `core.outbox`/`core.outboxSignal`
 * (call `core.outboxSignal.notifyNew()` after the transaction commits).
 *
 * Put the slice's endpoints, services, handlers and jobs in files of their own (packages after the C# namespaces, in lower case), and only
 * register them below. Everything here is called already: nothing else has to be wired.
 */
class OrgBookingsSlice(val core: CoreServices) : Slice() {
    /** The bookings of an organisation, made by its members. */
    val tenantBookings: TenantBookings by lazy { TenantBookings(core.db, core.outboxSignal, core.outbox, core.calendarOutbox, core.metrics, core.clock) }

    override fun routes(r: Routes) {
        registerOrgBookings(r, tenantBookings)
        registerFacilitiesBookable(r)
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList() // TODO(OrgBookings): the handlers of this slice's message types, if any

    override fun backgroundJobs(): List<BackgroundJob> = emptyList() // TODO(OrgBookings): BackgroundJob("name") { ... } for what runs for as long as the application does

    override fun startupChecks(): List<StartupCheck> = emptyList() // TODO(OrgBookings): what has to hold before requests are served
}
