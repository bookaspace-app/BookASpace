package app.bookaspace.fbs.auth.clerk

import app.bookaspace.fbs.accounts.Account
import app.bookaspace.fbs.accounts.AccountRepository
import app.bookaspace.fbs.auth.Principal
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.members.MemberRepository
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.tenancy.AuditLog
import java.time.Clock
import java.util.UUID
import org.slf4j.LoggerFactory

/**
 * Who is making the request, as an account, made the first time they are seen. There is one for each request.
 *
 * Their account is null if the request isn't signed in with Clerk, or the account has been deleted. A name or email that has changed with Clerk is
 * changed here, and in the organisations where they are still called by it.
 */
class CurrentAccount(db: Database, private val metrics: FbsMetrics, private val clock: Clock, private val principal: Principal?) {
    private val accounts = AccountRepository(db)
    private val members = MemberRepository(db)
    private val audit = AuditLog(db, clock)
    private var account: Account? = null
    private var resolved = false
    private val log = LoggerFactory.getLogger(CurrentAccount::class.java)

    suspend fun get(): Account? {
        if (resolved) return account

        val clerkUserId = principal?.claim("sub")
        if (principal == null || principal.scheme != ClerkAuthentication.SCHEME || clerkUserId.isNullOrEmpty()) {
            resolved = true
            return null
        }

        val name = trim(principal.claim("name"), 200)
        val email = trim(principal.claim("email"), 320)

        var found = accounts.findByClerkUserId(clerkUserId)
        if (found == null) {
            val created = Account(id = UUID.randomUUID(), clerkUserId = clerkUserId, name = name, email = email, createdAt = clock.instant())
            found =
                try {
                    accounts.insert(created)
                    metrics.accountsCreated.add(1)
                    created
                } catch (e: Exception) {
                    if (!e.isDuplicate()) throw e
                    // A request at the same moment made it first
                    accounts.findByClerkUserId(clerkUserId)
                }
        } else if (!found.isDeleted && ((name != null && found.name != name) || (email != null && found.email != email))) {
            val before = found.memberName
            found = found.copy(name = name ?: found.name, email = email ?: found.email)
            accounts.save(found)
            val after = found.memberName
            if (before != null && after != null && before != after) {
                for (place in members.renameFollowing(found.id, before, after, clock.instant())) {
                    audit.write(place.tenantId, place.id, "member.renamed", "Changed their name, with the name on their account.", "member", place.id)
                }
            }
        }

        resolved = true
        if (found == null) return null
        if (found.isDeleted) {
            log.warn("A deleted account {} was used with a session token that hasn't expired", found.id)
            return null
        }

        return found.also { account = it }
    }

    private fun trim(value: String?, length: Int): String? = if (value.isNullOrBlank()) null else value.trim().take(length)
}
