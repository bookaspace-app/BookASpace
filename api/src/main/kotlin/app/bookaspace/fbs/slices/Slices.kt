package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices

/**
 * Every slice of the API, made lazily from [CoreServices]. This is the one place that lists them. A slice reaches another's service through this (`core.slices.legacyBookings.bookingService`), through an
 * interface that lives outside both, so slices don't depend on each other's files.
 */
class Slices(private val core: CoreServices) {
    /** Org/Units, Tenants/Post and Me/Get. */
    val foundation: FoundationSlice by lazy { FoundationSlice(core) }

    /** Signing in with a phone number: `/Auth`, `/Facility`, `/NominalRoll`, `/Admin/Users` */
    val legacyAuth: LegacyAuthSlice by lazy { LegacyAuthSlice(core) }

    /** Bookings of the tenant the phone number sign-in belongs to: `/Booking`, `/Admin/Bookings`, `DatabaseBookingService`, the booking events */
    val legacyBookings: LegacyBookingsSlice by lazy { LegacyBookingsSlice(core) }

    /** The outbox dispatcher, Telegram notifications, `POST /Bot`, `/Me/Telegram` */
    val outbox: OutboxSlice by lazy { OutboxSlice(core) }

    /** Google Calendar sync, `/t/{slug}/Calendar` */
    val calendar: CalendarSlice by lazy { CalendarSlice(core) }

    /** `AccountErasure`, `SvixSignature`, `/Webhooks/Clerk`, `/Me/Export` */
    val clerkAccounts: ClerkAccountsSlice by lazy { ClerkAccountsSlice(core) }

    /** `/Tenants/{slug}/Deletion`, `/t/{slug}` and its Me, Settings, Facilities, Audit and Export, `TenantDeletions`, `TenantPurges`, `TenantSuspensions` */
    val tenants: TenantsSlice by lazy { TenantsSlice(core) }

    /** `/t/{slug}/Members`, `/t/{slug}/Invites`, `/Invites`, `/Claims`, `MemberClaims` */
    val members: MembersSlice by lazy { MembersSlice(core) }

    /** `TenantBookings`, `/t/{slug}/Bookings`, `/t/{slug}/Facilities/Bookable` */
    val orgBookings: OrgBookingsSlice by lazy { OrgBookingsSlice(core) }

    /** Rate limiting, middleware, health, `DatabaseGauges`, forwarded headers, CORS, compression, OpenAPI/Scalar, OTLP */
    val platform: PlatformSlice by lazy { PlatformSlice(core) }

    /** All of them, in the order they are asked in (which is the order of registration). */
    val all: List<Slice> by lazy { listOf(foundation, platform, legacyAuth, legacyBookings, outbox, calendar, clerkAccounts, tenants, members, orgBookings) }

    internal fun close() {
        // Only the slices that were made have anything to free
        all.forEach { it.close() }
    }
}
