package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

/**
 * Someone who signs in, with the account Clerk keeps for them. It is made the first time they are seen, from
 * what their session token says, and belongs to no tenant: they are a member of one, or several, through
 * [TenantMember].
 */
data class UserAccount(
    val id: UUID,
    /** Clerk's ID for them, the `sub` of their session token. */
    val clerkUserId: String,
    val name: String? = null,
    val email: String? = null,
    val createdAt: Instant = Instant.now(),
    /** When Clerk said the account was deleted. What they made is kept, without them in it. */
    val deletedAt: Instant? = null,
)

object UserAccounts : Table("UserAccount") {
    val id = uuidText("Id")
    val clerkUserId = varchar("ClerkUserId", 64)
    val name = varchar("Name", 200).nullable()
    val email = varchar("Email", 320).nullable()
    val createdAt = instant("CreatedAt")
    val deletedAt = instant("DeletedAt").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_UserAccount_ClerkUserId", clerkUserId)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: UserAccount) {
        this[UserAccounts.id] = e.id
        this[UserAccounts.clerkUserId] = e.clerkUserId
        this[UserAccounts.name] = e.name
        this[UserAccounts.email] = e.email
        this[UserAccounts.createdAt] = e.createdAt
        this[UserAccounts.deletedAt] = e.deletedAt
    }

    fun insert(e: UserAccount) = insert { it.from(e) }
}

fun ResultRow.toUserAccount() =
    UserAccount(
        id = this[UserAccounts.id],
        clerkUserId = this[UserAccounts.clerkUserId],
        name = this[UserAccounts.name],
        email = this[UserAccounts.email],
        createdAt = this[UserAccounts.createdAt],
        deletedAt = this[UserAccounts.deletedAt],
    )
