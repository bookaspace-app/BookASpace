package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
import java.time.Instant
import java.util.UUID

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

object UserAccounts : Table<UserAccount>("UserAccount") {
    val id = uuid("Id", UserAccount::id).primaryKey()
    val clerkUserId = string("ClerkUserId", 64, UserAccount::clerkUserId)
    val name = stringOrNull("Name", 200, UserAccount::name)
    val email = stringOrNull("Email", 320, UserAccount::email)
    val createdAt = instant("CreatedAt", get = UserAccount::createdAt)
    val deletedAt = instantOrNull("DeletedAt", get = UserAccount::deletedAt)

    init {
        uniqueIndex("UX_UserAccount_ClerkUserId", clerkUserId)
    }

    override fun read(row: Row) =
        UserAccount(
            id = row[id],
            clerkUserId = row[clerkUserId],
            name = row[name],
            email = row[email],
            createdAt = row[createdAt],
            deletedAt = row[deletedAt],
        )
}
