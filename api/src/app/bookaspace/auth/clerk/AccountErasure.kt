package app.bookaspace.auth.clerk

import app.bookaspace.data.Repositories
import app.bookaspace.telemetry.BookASpaceMetrics
import java.time.Clock
import java.util.UUID
import org.slf4j.LoggerFactory

/**
 * What happens when Clerk says somebody deleted their account: they are taken out of everything, and what they made stays,
 * without them in it. Bookings are kept with who made them, but as a former member, and who they are is no longer kept.
 *
 * The contact written on a booking is what somebody typed for that booking, and stays with it, even if it is their own name
 * or number.
 */
class AccountErasure(private val repos: Repositories, private val metrics: BookASpaceMetrics, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(AccountErasure::class.java)

    /** Whether there was an account to erase: false if they never signed in here, or it was done already. */
    suspend fun erase(clerkUserId: String): Boolean {
        val now = clock.instant()

        val tenantIds: List<UUID> =
            repos.db.transaction {
                val account = repos.accounts.lockByClerkUserId(clerkUserId)
                if (account == null || account.isDeleted) return@transaction null

                val places = repos.members.ofAccount(account.id, forUpdate = true)
                repos.accounts.save(account.erased(now))
                places.forEach { repos.members.save(it.detached(now)) }
                repos.telegram.unlink(account.id)
                repos.telegram.deleteToken(account.id)
                repos.members.deleteAllClaimTokens(account.id)
                places.map { it.tenantId }.distinct()
            } ?: return false

        metrics.accountsErased.add(1)

        // An organisation whose only admin deleted their account can't be managed until somebody who runs the system makes another
        for (tenantId in tenantIds) {
            if (!repos.members.hasActiveAdmin(tenantId)) {
                log.warn("Organisation {} has no admin now that an account was deleted. Make one with promote-admin.", tenantId)
            }
        }

        return true
    }
}
