package app.bookaspace.fbs.data.entities

import org.jetbrains.exposed.v1.core.Table

/** Every table the API has, which is what the schema is made from and checked against. In the order the tables are created in. */
object Tables {
    val all: List<Table> =
        listOf(
            AuditEntries,
            Bookings,
            BookingCalendarEvents,
            CalendarConnections,
            Facilities,
            FacilityUnitAccesses,
            LoginOtps,
            MemberClaimTokens,
            OutboxMessages,
            RosterEntries,
            TelegramLinks,
            Tenants,
            TenantInvites,
            TenantMembers,
            Units,
            UserAccounts,
        )
}
