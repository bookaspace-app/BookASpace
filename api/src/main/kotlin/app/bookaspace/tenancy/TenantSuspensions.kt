package app.bookaspace.tenancy

import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.tenants.TenantStatus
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
class TenantSuspensions(db: Database, private val clock: Clock = Clock.systemUTC()) {
    private val repos = Repositories(db)
    private val audit = AuditLog(db, clock)

    suspend fun set(tenantSlug: String, suspended: Boolean): SuspensionOutcome {
        val tenant = repos.tenants.findBySlug(tenantSlug) ?: return SuspensionOutcome.NoSuchOrganization
        if (tenant.status == TenantStatus.PendingDeletion) return SuspensionOutcome.PendingDeletion

        val wanted = if (suspended) TenantStatus.Suspended else TenantStatus.Active
        if (tenant.status == wanted) return SuspensionOutcome.AlreadyThatWay

        val id = tenant.id
        repos.tenants.setStatus(id, wanted, null, clock.instant())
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

    /** Every organisation, the newest first, with how many people it has and how much it has been used. */
    suspend fun list(): List<TenantSummary> {
        val since = clock.instant().minusSeconds(24 * 3600L)
        val people = repos.members.countNotRemovedByTenant()
        val bookings = repos.bookings.countCreatedSinceByTenant(since)

        return repos.tenants.all().asReversed().map { t ->
            TenantSummary(t.slug, t.name, t.status, people[t.id] ?: 0, bookings[t.id] ?: 0, t.createdAt)
        }
    }
}
