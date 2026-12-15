package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.Table
import app.bookaspace.fbs.data.entities.AuditEntries
import app.bookaspace.fbs.data.entities.BookingCalendarEvents
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.CalendarConnections
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.MemberClaimTokens
import app.bookaspace.fbs.data.entities.OutboxMessages
import app.bookaspace.fbs.data.entities.RosterEntries
import app.bookaspace.fbs.data.entities.TenantInvites
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.data.entities.Units
import java.time.Instant

enum class PurgeOutcome {
    /** It, and everything of it, is deleted. */
    Purged,

    NotFound,

    /** It isn't to be deleted, or it is but not yet: nothing was done. */
    NotDue,
}

/** What was deleted, by what it was, or would have been if this was a dry run. */
data class PurgeResult(val slug: String, val outcome: PurgeOutcome, val deleted: Map<String, Int>) {
    val total: Int get() = deleted.values.sum()
}

/**
 * Deleting an organisation for good, and everything of it, once it has been asked for and the time to change one's mind has
 * passed. It is for whoever runs the system, from the migrator, on a schedule. People stay: their accounts, and the chats
 * they connected, are theirs and not the organisation's. What was copied to a Google Calendar stays there, as that
 * is the organisation's own.
 */
class TenantPurges(private val db: Database) {
    /** The organisations that were asked to be deleted, and can be now. (`DueAsync`) */
    suspend fun due(now: Instant): List<String> =
        db.query("SELECT Slug FROM Tenant WHERE Status = ? AND DeleteAfter IS NOT NULL AND DeleteAfter <= ? ORDER BY DeleteAfter", TenantStatus.PendingDeletion, now) {
            it.string(1)
        }

    /**
     * (`PurgeAsync`)
     *
     * @param early Whether it can be before the time is up: for when somebody has to be erased sooner, and an admin has asked for it to be deleted.
     * @param dryRun Only say what would be deleted.
     */
    suspend fun purge(slug: String, now: Instant, early: Boolean, dryRun: Boolean): PurgeResult =
        db.transaction {
            // Locked, and looked at again in the lock: an admin restoring it at this moment either did before, and it stays, or is told there is nothing to restore
            val tenant = db.selectOne(Tenants, "WHERE Slug = ? FOR UPDATE", slug) ?: return@transaction PurgeResult(slug, PurgeOutcome.NotFound, emptyMap())

            val deleteAfter = tenant.deleteAfter
            if (tenant.status != TenantStatus.PendingDeletion || (!early && (deleteAfter == null || deleteAfter > now))) {
                return@transaction PurgeResult(slug, PurgeOutcome.NotDue, emptyMap())
            }

            val id = tenant.id
            val deleted = LinkedHashMap<String, Int>()
            for ((name, table) in owned) {
                deleted[name] =
                    if (dryRun) {
                        db.count("SELECT COUNT(*) FROM ${table.sql} WHERE TenantId = ?", id).toInt()
                    } else {
                        db.execute("DELETE FROM ${table.sql} WHERE TenantId = ?", id)
                    }
            }

            // The organisation itself goes last
            deleted["Tenant"] = if (dryRun) 1 else db.execute("DELETE FROM Tenant WHERE Id = ?", id)

            // A dry run changed nothing, so there is nothing to commit
            PurgeResult(slug, PurgeOutcome.Purged, deleted)
        }

    companion object {
        /**
         * What belongs to an organisation, and is deleted with it. Everything with a `TenantId` is here, and a test says so: the
         * one that is added and left out would be kept for good after the organisation was deleted.
         */
        val tenantOwned: List<Table<*>> =
            listOf(
                AuditEntries,
                BookingCalendarEvents,
                Bookings,
                CalendarConnections,
                FacilityUnitAccesses,
                Facilities,
                MemberClaimTokens,
                OutboxMessages,
                RosterEntries,
                TenantInvites,
                TenantMembers,
                Units,
            )

        /**
         * The keys of [PurgeResult.deleted], in the order things are deleted. The C# used `nameof` of its type aliases for the facility and the unit,
         * so those two are called `DataFacility` and `DataUnit`.
         */
        private val owned: List<Pair<String, Table<*>>> =
            listOf(
                "AuditEntry" to AuditEntries,
                "BookingCalendarEvent" to BookingCalendarEvents,
                "Booking" to Bookings,
                "CalendarConnection" to CalendarConnections,
                "FacilityUnitAccess" to FacilityUnitAccesses,
                "DataFacility" to Facilities,
                "MemberClaimToken" to MemberClaimTokens,
                "OutboxMessage" to OutboxMessages,
                "RosterEntry" to RosterEntries,
                "TenantInvite" to TenantInvites,
                "TenantMember" to TenantMembers,
                "DataUnit" to Units,
            )
    }
}
