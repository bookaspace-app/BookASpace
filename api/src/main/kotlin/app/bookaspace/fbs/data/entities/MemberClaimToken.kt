package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID

/**
 * A one-time token in the Telegram link a signed-in user opens to claim their imported member (see
 * `Claims.MemberClaims`). Valid once, for 10 minutes; only its SHA-256 hash is stored.
 */
data class MemberClaimToken(
    val id: UUID,
    /** The account that asked for the link, and that the claimed member is attached to. */
    val userId: UUID,
    val tenantId: UUID,
    val tokenHash: String,
    val expiresAt: Instant,
    val usedAt: Instant? = null,
)
