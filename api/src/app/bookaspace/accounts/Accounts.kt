package app.bookaspace.accounts

import app.bookaspace.data.Database
import app.bookaspace.data.insertAll
import app.bookaspace.data.saveWhere
import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll

/** Who signs in: one for each person Clerk knows, made the first time they are seen. The `accounts` table. */
object Accounts : UUIDTable("accounts") {
    /** Clerk's ID for them, the `sub` of their session token. */
    val clerkUserId = varchar("clerk_user_id", 64).uniqueIndex("ux_accounts_clerk_user_id")
    val name = varchar("name", 200).nullable()
    val email = varchar("email", 320).nullable()
    val createdAt = timestamp("created_at")

    /** When Clerk said the account was deleted. What they made is kept, without them in it. */
    val deletedAt = timestamp("deleted_at").nullable()
}

/** An account. The aggregate root of the accounts package. */
data class Account(
    val id: UUID,
    val clerkUserId: String,
    val name: String? = null,
    val email: String? = null,
    val createdAt: Instant = Instant.now(),
    val deletedAt: Instant? = null,
) {
    val isDeleted: Boolean get() = deletedAt != null

    /** What they are called when they join an organisation: their name, or their email if they have none. */
    val memberName: String? get() = (name ?: email)?.take(200)

    /** What is left once Clerk says the account was deleted: that it was, and nothing about who they were. */
    fun erased(at: Instant): Account = copy(name = null, email = null, deletedAt = at)
}

/**
 * The only code that touches [Accounts]. Every method can be called in or out of a transaction: out of one it makes its own, in one it takes part, so a use
 * case that needs several repositories in one transaction wraps them in `db.transaction { }`.
 */
class AccountRepository(private val db: Database) {
    suspend fun find(id: UUID): Account? = db.transaction { Accounts.selectAll().where { Accounts.id eq id }.firstOrNull()?.toAccount() }

    /** The account, held until the transaction ends: for what must be decided one request at a time for the same person. */
    suspend fun lock(id: UUID): Account? = db.transaction { Accounts.selectAll().where { Accounts.id eq id }.forUpdate().firstOrNull()?.toAccount() }

    suspend fun findByClerkUserId(clerkUserId: String): Account? =
        db.transaction { Accounts.selectAll().where { Accounts.clerkUserId eq clerkUserId }.firstOrNull()?.toAccount() }

    /** The account of the Clerk user, held until the transaction ends. */
    suspend fun lockByClerkUserId(clerkUserId: String): Account? =
        db.transaction { Accounts.selectAll().where { Accounts.clerkUserId eq clerkUserId }.forUpdate().firstOrNull()?.toAccount() }

    /** Adds a new one. A second account for the same Clerk user is refused with a duplicate-key error (see `isDuplicate`). */
    suspend fun insert(account: Account) {
        db.transaction { Accounts.insert { it.write(account) } }
    }

    /** Adds the account, or changes the one with its ID: for what must not fail when it is done twice (the importer). */
    suspend fun save(account: Account) {
        db.transaction { Accounts.saveWhere({ Accounts.id eq account.id }) { it.write(account) } }
    }

    suspend fun findAll(ids: Collection<UUID>): List<Account> =
        db.transaction { if (ids.isEmpty()) emptyList() else Accounts.selectAll().where { Accounts.id inList ids }.map { it.toAccount() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertAll(accounts: List<Account>) {
        db.transaction { Accounts.insertAll(accounts) { write(it) } }
    }

    suspend fun delete(id: UUID) {
        db.transaction { Accounts.deleteWhere { Accounts.id eq id } }
    }

    private fun UpdateBuilder<*>.write(a: Account) {
        this[Accounts.id] = a.id
        this[Accounts.clerkUserId] = a.clerkUserId
        this[Accounts.name] = a.name
        this[Accounts.email] = a.email
        this[Accounts.createdAt] = a.createdAt
        this[Accounts.deletedAt] = a.deletedAt
    }

    private fun ResultRow.toAccount() =
        Account(this[Accounts.id].value, this[Accounts.clerkUserId], this[Accounts.name], this[Accounts.email], this[Accounts.createdAt], this[Accounts.deletedAt])
}
