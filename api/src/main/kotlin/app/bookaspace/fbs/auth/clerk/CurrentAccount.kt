package app.bookaspace.fbs.auth.clerk

import app.bookaspace.fbs.auth.Principal
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.UserAccount
import app.bookaspace.fbs.data.entities.UserAccounts
import app.bookaspace.fbs.data.entities.toUserAccount
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.tenancy.AuditLog
import app.bookaspace.fbs.tenancy.MemberNames
import java.time.Clock
import java.util.UUID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory

/**
 * Who is making the request, as an account, made the first time they are seen. There is one for each request ([app.bookaspace.fbs.http.RequestScope.currentAccount]).
 *
 * Their account is null if the request isn't signed in with Clerk, or the account has been deleted. A name or email that has changed with Clerk is
 * changed here, and in the organisations where they are still called by it (see [MemberNames]).
 */
class CurrentAccount(private val db: Database, private val metrics: FbsMetrics, private val clock: Clock, private val principal: Principal?) {
    private var account: UserAccount? = null
    private var resolved = false
    private val log = LoggerFactory.getLogger(CurrentAccount::class.java)

    suspend fun get(): UserAccount? {
        if (resolved) return account

        val clerkUserId = principal?.claim("sub")
        if (principal == null || principal.scheme != ClerkAuthentication.SCHEME || clerkUserId.isNullOrEmpty()) {
            resolved = true
            return null
        }

        val name = trim(principal.claim("name"), 200)
        val email = trim(principal.claim("email"), 320)

        suspend fun load() = db.transaction { UserAccounts.selectAll().where { UserAccounts.clerkUserId eq clerkUserId }.firstOrNull()?.toUserAccount() }

        var found = load()
        if (found == null) {
            found = UserAccount(id = UUID.randomUUID(), clerkUserId = clerkUserId, name = name, email = email, createdAt = clock.instant())
            try {
                db.transaction { UserAccounts.insert(found!!) }
                metrics.accountsCreated.add(1)
            } catch (e: Exception) {
                if (!e.isDuplicate()) throw e
                // A request at the same moment made it first
                found = load()
            }
        } else if (found.deletedAt == null && ((name != null && found.name != name) || (email != null && found.email != email))) {
            val before = MemberNames.of(found)
            found = found.copy(name = name ?: found.name, email = email ?: found.email)
            val renamed = found
            db.transaction { UserAccounts.update({ UserAccounts.id eq renamed.id }) { it[UserAccounts.name] = renamed.name; it[UserAccounts.email] = renamed.email } }
            MemberNames.followAccount(db, AuditLog(db, clock), found, before)
        }

        resolved = true
        if (found == null) return null
        if (found.deletedAt != null) {
            log.warn("A deleted account {} was used with a session token that hasn't expired", found.id)
            return null.also { account = null }
        }

        return found.also { account = it }
    }

    private fun trim(value: String?, length: Int): String? =
        if (value.isNullOrBlank()) null else value.trim().let { if (it.length > length) it.substring(0, length) else it }
}
