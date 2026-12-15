package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices

/**
 * Every slice of the API, made lazily from [CoreServices]. This is the one place that lists them, and it is complete: a slice agent fills in its own
 * `<Name>Slice.kt` and nothing here. A slice reaches another's service through this (`core.slices.legacyBookings.bookingService`), through the
 * interface that the foundation defines for it, so slices don't depend on each other's files.
 */
class Slices(private val core: CoreServices) {
    /** The exemplar, and the endpoints the harness needs: Org/Units, Tenants/Post, Me/Get. */
    val foundation: FoundationSlice by lazy { FoundationSlice(core) }

    /** `Endpoints/Auth/…`, `Facility/…`, `NominalRoll/…`, `Admin/Users/…` */
    val legacyAuth: LegacyAuthSlice by lazy { LegacyAuthSlice(core) }

    /** `DatabaseBookingService`, `Endpoints/Booking/…`, `Admin/Bookings/…`, `BackgroundPublisher`, `EventHandlers/…` */
    val legacyBookings: LegacyBookingsSlice by lazy { LegacyBookingsSlice(core) }

    /** `OutboxDispatcher`, `Notifications/…`, `Endpoints/Bot/…`, `TelegramLinks/…`, `Endpoints/Me/Telegram/…` */
    val outbox: OutboxSlice by lazy { OutboxSlice(core) }

    /** `CalendarSync/…`, `Endpoints/Org/Calendar/…` */
    val calendar: CalendarSlice by lazy { CalendarSlice(core) }

    /** `AccountErasure`, `SvixSignature`, `Endpoints/Webhooks/…`, `Endpoints/Me/Export/…`, the tests of `Me/Get` */
    val clerkAccounts: ClerkAccountsSlice by lazy { ClerkAccountsSlice(core) }

    /** `Endpoints/Tenants/…` (but `Post`), `Org/Get|Me|Settings|Facilities|Audit|Export`, `TenantDeletions|Purges|Suspensions` */
    val tenants: TenantsSlice by lazy { TenantsSlice(core) }

    /** `Org/Members|Invites`, `Endpoints/Invites|Claims`, `Claims/…` */
    val members: MembersSlice by lazy { MembersSlice(core) }

    /** `TenantBookings`, `Endpoints/Org/Bookings/…`, `Org/Facilities/Bookable` */
    val orgBookings: OrgBookingsSlice by lazy { OrgBookingsSlice(core) }

    /** `RateLimiting`, `Middleware`, `Health`, `DatabaseGauges`, forwarded headers, CORS, compression, OpenAPI/Scalar, OTLP, the startup tests */
    val platform: PlatformSlice by lazy { PlatformSlice(core) }

    /** All of them, in the order they are asked in (which is the order of registration). */
    val all: List<Slice> by lazy { listOf(foundation, platform, legacyAuth, legacyBookings, outbox, calendar, clerkAccounts, tenants, members, orgBookings) }

    internal fun close() {
        // Only the slices that were made have anything to free
        all.forEach { it.close() }
    }
}
