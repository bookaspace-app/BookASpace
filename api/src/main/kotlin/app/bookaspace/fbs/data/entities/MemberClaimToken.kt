package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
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

object MemberClaimTokens : Table<MemberClaimToken>("MemberClaimToken") {
    val id = uuid("Id", MemberClaimToken::id).primaryKey()
    val userId = uuid("UserId", MemberClaimToken::userId)
    val tenantId = uuid("TenantId", MemberClaimToken::tenantId)
    val tokenHash = string("TokenHash", 64, MemberClaimToken::tokenHash)
    val expiresAt = instant("ExpiresAt", microseconds = true, get = MemberClaimToken::expiresAt)
    val usedAt = instantOrNull("UsedAt", get = MemberClaimToken::usedAt)

    init {
        uniqueIndex("UX_MemberClaimToken_TokenHash", tokenHash)
        index("IX_MemberClaimToken_UserId_TenantId", userId, tenantId)
    }

    override fun read(row: Row) =
        MemberClaimToken(
            id = row[id],
            userId = row[userId],
            tenantId = row[tenantId],
            tokenHash = row[tokenHash],
            expiresAt = row[expiresAt],
            usedAt = row[usedAt],
        )
}
