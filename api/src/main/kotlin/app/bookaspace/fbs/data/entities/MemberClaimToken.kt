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

object MemberClaimTokens : Table("MemberClaimToken") {
    val id = uuidText("Id")
    val userId = uuidText("UserId")
    val tenantId = uuidText("TenantId")
    val tokenHash = varchar("TokenHash", 64)
    val expiresAt = instant("ExpiresAt", fractional = true)
    val usedAt = instant("UsedAt").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_MemberClaimToken_TokenHash", tokenHash)
        index("IX_MemberClaimToken_UserId_TenantId", false, userId, tenantId)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: MemberClaimToken) {
        this[MemberClaimTokens.id] = e.id
        this[MemberClaimTokens.userId] = e.userId
        this[MemberClaimTokens.tenantId] = e.tenantId
        this[MemberClaimTokens.tokenHash] = e.tokenHash
        this[MemberClaimTokens.expiresAt] = e.expiresAt
        this[MemberClaimTokens.usedAt] = e.usedAt
    }

    fun insert(e: MemberClaimToken) = insert { it.from(e) }
}

fun ResultRow.toMemberClaimToken() =
    MemberClaimToken(
        id = this[MemberClaimTokens.id],
        userId = this[MemberClaimTokens.userId],
        tenantId = this[MemberClaimTokens.tenantId],
        tokenHash = this[MemberClaimTokens.tokenHash],
        expiresAt = this[MemberClaimTokens.expiresAt],
        usedAt = this[MemberClaimTokens.usedAt],
    )
