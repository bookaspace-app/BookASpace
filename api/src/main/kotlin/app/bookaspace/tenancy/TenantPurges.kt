package app.bookaspace.tenancy

import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.tenants.TenantStatus
import java.time.Instant

enum class PurgeOutcome {
    /** It, and everything of it, is deleted. */
    Purged,

    NotFound,

    /** It isn't to be deleted, or it is but not yet: nothing was done. */
    NotDue,
}

/** What was deleted, by table, or would have been if this was a dry run. */
data class PurgeResult(val slug: String, val outcome: PurgeOutcome, val deleted: Map<String, Int>)

/**
 * Deleting an organisation for good, and everything of it, once it has been asked for and the time to change one's mind has
 * passed. It is for whoever runs the system, from the migrator, on a schedule. People stay: their accounts, and the chats
 * they connected, are theirs and not the organisation's. What was copied to a Google Calendar stays there, as that
 * is the organisation's own.
 */
class TenantPurges(private val db: Database) {
    private val repos = Repositories(db)

    /** The organisations that were asked to be deleted, and can be now. */
    suspend fun due(now: Instant): List<String> = repos.tenants.dueForPurge(now)

    /**
     * Everything is deleted in one transaction, or nothing is.
     *
     * @param early Whether it can be before the time is up: for when somebody has to be erased sooner, and an admin has asked for it to be deleted.
     * @param dryRun Only say what would be deleted.
     */
    suspend fun purge(slug: String, now: Instant, early: Boolean, dryRun: Boolean): PurgeResult =
        db.transaction {
            // Locked, and looked at again in the lock: an admin restoring it at this moment either did before, and it stays, or is told there is nothing to restore
            val tenant = repos.tenants.lockBySlug(slug) ?: return@transaction PurgeResult(slug, PurgeOutcome.NotFound, emptyMap())

            val deleteAfter = tenant.deleteAfter
            if (tenant.status != TenantStatus.PendingDeletion || (!early && (deleteAfter == null || deleteAfter > now))) {
                return@transaction PurgeResult(slug, PurgeOutcome.NotDue, emptyMap())
            }

            val counts = repos.tenants.ownedRowCounts(tenant.id)
            if (!dryRun) repos.tenants.delete(tenant.id)
            PurgeResult(slug, PurgeOutcome.Purged, counts)
        }
}
