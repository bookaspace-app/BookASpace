package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Table

/** Every table the API has, which is what the schema is made from and checked against. In the order the tables are created in. */
object Tables {
    val all: List<Table<*>> =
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

    /** By name, as the database has it: `Tables.named("Booking")`. */
    fun named(name: String): Table<*> = all.first { it.tableName == name }
}
