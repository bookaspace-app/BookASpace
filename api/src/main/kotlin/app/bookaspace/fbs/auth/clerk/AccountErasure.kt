package app.bookaspace.fbs.auth.clerk

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.legacy.UserAccounts
import app.bookaspace.fbs.telemetry.FbsMetrics
import java.time.Instant
import java.util.UUID
import org.slf4j.LoggerFactory

/**
 * What happens when Clerk says somebody deleted their account: they are taken out of everything, and what they made stays,
 * without them in it. Bookings are kept with who made them, but as a former member, and who they are is no longer kept.
 *
 * The point of contact written on a booking is what somebody typed for that booking, and stays with it, even if it is their own name
 * or number.
 */
class AccountErasure(private val db: Database, private val metrics: FbsMetrics) {
    private val log = LoggerFactory.getLogger(AccountErasure::class.java)

    /** Whether there was an account to erase: false if they never signed in here, or it was done already. */
    suspend fun erase(clerkUserId: String): Boolean {
        val now = Instant.now()

        val tenantIds: List<UUID> =
            db.legacyTransaction {
                val account = db.selectOne(UserAccounts, "WHERE ClerkUserId = ? FOR UPDATE", clerkUserId)
                if (account == null || account.deletedAt != null) return@legacyTransaction null

                val userId = account.id
                val places = db.query("SELECT TenantId FROM TenantMember WHERE UserId = ? FOR UPDATE", userId) { it.uuid(1) }
                db.execute("UPDATE UserAccount SET DeletedAt = ?, Name = NULL, Email = NULL WHERE Id = ?", now, userId)
                // Not an admin, not told anything, not found by their number, and their name is not kept, but the place stays, as bookings refer to it
                db.execute(
                    "UPDATE TenantMember SET DisplayName = ?, Phone = NULL, LegacyChatId = NULL, Role = ?, NotificationScope = ?, Status = ? WHERE UserId = ?",
                    FORMER_MEMBER_NAME,
                    MemberRole.Member,
                    NotificationScope.None,
                    MemberStatus.Removed,
                    userId,
                )
                db.execute("DELETE FROM TelegramLink WHERE UserId = ?", userId)
                db.execute("DELETE FROM MemberClaimToken WHERE UserId = ?", userId)
                places.distinct()
            } ?: return false

        metrics.accountsErased.add(1)

        // An organisation whose only admin deleted their account can't be managed until somebody who runs the system makes another
        for (tenantId in tenantIds) {
            if (!db.exists("SELECT 1 FROM TenantMember WHERE TenantId = ? AND Role = ? AND Status = ?", tenantId, MemberRole.Admin, MemberStatus.Active)) {
                log.warn("Organisation {} has no admin now that an account was deleted. Make one with promote-admin.", tenantId)
            }
        }

        return true
    }

    companion object {
        const val FORMER_MEMBER_NAME = "Former member"
    }
}
