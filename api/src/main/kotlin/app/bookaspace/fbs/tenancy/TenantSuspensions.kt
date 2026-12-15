package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.entities.Tenants
import java.time.Clock
import java.time.Instant

enum class SuspensionOutcome {
    /** It was active and is suspended now, or was suspended and is active now. */
    Changed,

    /** It was that way already, so nothing was done. */
    AlreadyThatWay,

    NoSuchOrganization,

    /** It is to be deleted, which is more than suspended: restore it first. */
    PendingDeletion,
}

/** What is known of an organisation, for whoever runs the system to choose which to suspend. */
data class TenantSummary(val slug: String, val name: String, val status: TenantStatus, val people: Int, val bookingsInLastDay: Int, val createdAt: Instant)

/**
 * Stopping an organisation being used, and starting it again. This is for whoever runs the system, when one is being used
 * to abuse it: nobody in a suspended organisation can use it, its admins included, and nothing is deleted.
 */
class TenantSuspensions(private val db: Database, private val clock: Clock = Clock.systemUTC()) {
    private val audit = AuditLog(db, clock)

    /** (`SetAsync`) */
    suspend fun set(tenantSlug: String, suspended: Boolean): SuspensionOutcome {
        val tenant = db.selectOne(Tenants, "WHERE Slug = ?", tenantSlug) ?: return SuspensionOutcome.NoSuchOrganization
        if (tenant.status == TenantStatus.PendingDeletion) return SuspensionOutcome.PendingDeletion

        val wanted = if (suspended) TenantStatus.Suspended else TenantStatus.Active
        if (tenant.status == wanted) return SuspensionOutcome.AlreadyThatWay

        val id = tenant.id
        db.execute("UPDATE Tenant SET Status = ? WHERE Id = ?", wanted, id)
        audit.write(
            id,
            null,
            if (suspended) "tenant.suspended" else "tenant.unsuspended",
            if (suspended) "Suspended by whoever runs the system." else "Made available again by whoever runs the system.",
            "tenant",
            id,
        )
        return SuspensionOutcome.Changed
    }

    /** (`ListAsync`) Every organisation, the newest first, with how many people it has and how much it has been used. */
    suspend fun list(): List<TenantSummary> {
        val since = clock.instant().minusSeconds(24 * 3600L)
        val tenants: List<Tenant> = db.select(Tenants, "ORDER BY CreatedAt DESC")
        val people =
            db.query("SELECT TenantId, COUNT(Id) FROM TenantMember WHERE Status <> ? GROUP BY TenantId", MemberStatus.Removed) { it.uuid(1) to it.int(2) }.toMap()
        val bookings = db.query("SELECT TenantId, COUNT(Id) FROM Booking WHERE CreatedAt > ? GROUP BY TenantId", since) { it.uuid(1) to it.int(2) }.toMap()

        return tenants.map { t ->
            TenantSummary(t.slug, t.name, t.status, people[t.id] ?: 0, bookings[t.id] ?: 0, t.createdAt)
        }
    }
}
