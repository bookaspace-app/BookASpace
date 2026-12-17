package app.bookaspace.fbs.data.entities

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
