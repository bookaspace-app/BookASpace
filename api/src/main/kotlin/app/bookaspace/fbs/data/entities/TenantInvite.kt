package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID

/**
 * A link an admin shares for people to join with, in a chat, as there is no email. Only a hash of the token is kept,
 * so what is stored can't be used to join.
 */
data class TenantInvite(
    val id: UUID,
    val tenantId: UUID,
    /** SHA-256 of the token, in lower case hex. */
    val tokenHash: String,
    /** What whoever joins with it is. */
    val role: MemberRole = MemberRole.Member,
    /** The unit whoever joins with it is put in, if any. */
    val unitId: UUID? = null,
    val expiresAt: Instant,
    val maxUses: Int,
    val uses: Int = 0,
    val revokedAt: Instant? = null,
    /** The admin who made it. */
    val createdByMemberId: UUID,
    val createdAt: Instant = Instant.now(),
)
