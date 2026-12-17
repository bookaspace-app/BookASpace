package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.legacy.Tenants
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

enum class DeletionOutcome {
    /** It is to be deleted now, or it was, and is restored now. */
    Changed,

    /** There is no such organisation, or they are not an admin of it, which are told the same way. */
    NotFound,

    /** Asked to delete what is to be deleted, or to restore what isn't, or what is not theirs to: nothing was done. */
    NotInThatState,
}

/** The outcome of [TenantDeletions.request], and when it is deleted for good, if it is now to be. */
data class DeletionRequest(val outcome: DeletionOutcome, val deleteAfter: Instant?)

/**
 * An admin deleting their organisation, which is done in two steps so that a mistake, or a change of mind, can be undone: it
 * is asked for, and nobody can use it from then, and it is deleted for good some days later, by [TenantPurges]. Until
 * then any admin of it can restore it, from where they are told it is to be deleted, as everything else of it is refused.
 */
class TenantDeletions(private val db: Database, private val limits: TenantLimits, private val clock: Clock = Clock.systemUTC()) {
    private val audit = AuditLog(db, clock)

    /** (`RequestAsync`) The outcome, and when it is deleted for good, if it is now to be. */
    suspend fun request(slug: String, accountId: UUID): DeletionRequest {
        val deleteAfter = clock.instant().plusSeconds(limits.deletionGraceDays * 86_400L)
        return db.legacyTransaction {
            val found = find(slug, accountId) ?: return@legacyTransaction DeletionRequest(DeletionOutcome.NotFound, null)
            val (tenant, admin) = found
            if (tenant.status != TenantStatus.Active) return@legacyTransaction DeletionRequest(DeletionOutcome.NotInThatState, null)

            val id = tenant.id
            db.execute("UPDATE Tenant SET Status = ?, DeleteAfter = ? WHERE Id = ?", TenantStatus.PendingDeletion, deleteAfter, id)
            audit.write(
                id,
                admin.id,
                "tenant.deletion_requested",
                "Asked for the organisation to be deleted, on ${DAY.format(deleteAfter)} at the earliest.",
                "tenant",
                id,
            )
            DeletionRequest(DeletionOutcome.Changed, deleteAfter)
        }
    }

    /** (`RestoreAsync`) */
    suspend fun restore(slug: String, accountId: UUID): DeletionOutcome =
        db.legacyTransaction {
            val found = find(slug, accountId) ?: return@legacyTransaction DeletionOutcome.NotFound
            val (tenant, admin) = found
            if (tenant.status != TenantStatus.PendingDeletion) return@legacyTransaction DeletionOutcome.NotInThatState

            val id = tenant.id
            db.execute("UPDATE Tenant SET Status = ?, DeleteAfter = NULL WHERE Id = ?", TenantStatus.Active, id)
            audit.write(id, admin.id, "tenant.restored", "Restored the organisation, which was to be deleted.", "tenant", id)
            DeletionOutcome.Changed
        }

    /** The organisation, locked, and the admin of it that the account is: nobody else can ask for this. */
    private suspend fun find(slug: String, accountId: UUID): Pair<Tenant, TenantMember>? {
        val tenant = db.selectOne(Tenants, "WHERE Slug = ? FOR UPDATE", slug) ?: return null
        val member =
            db.selectOne(
                TenantMembers,
                "WHERE TenantId = ? AND UserId = ? AND Role = ? AND Status = ?",
                tenant.id,
                accountId,
                MemberRole.Admin,
                MemberStatus.Active,
            ) ?: return null
        return tenant to member
    }

    private companion object {
        /** `d MMMM yyyy` */
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH).withZone(ZoneOffset.UTC)
    }
}
