package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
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

object TenantInvites : Table<TenantInvite>("TenantInvite") {
    val id = uuid("Id", TenantInvite::id).primaryKey()
    val tenantId = uuid("TenantId", TenantInvite::tenantId)
    val tokenHash = string("TokenHash", 64, TenantInvite::tokenHash)
    val role = intEnum("Role", TenantInvite::role)
    val unitId = uuidOrNull("UnitId", TenantInvite::unitId)
    val expiresAt = instant("ExpiresAt", get = TenantInvite::expiresAt)
    val maxUses = int("MaxUses", TenantInvite::maxUses)
    val uses = int("Uses", TenantInvite::uses)
    val revokedAt = instantOrNull("RevokedAt", get = TenantInvite::revokedAt)
    val createdByMemberId = uuid("CreatedByMemberId", TenantInvite::createdByMemberId)
    val createdAt = instant("CreatedAt", get = TenantInvite::createdAt)

    init {
        uniqueIndex("UX_TenantInvite_TokenHash", tokenHash)
        index("IX_TenantInvite_TenantId_CreatedAt", tenantId.asc(), createdAt.desc())
    }

    override fun read(row: Row) =
        TenantInvite(
            id = row[id],
            tenantId = row[tenantId],
            tokenHash = row[tokenHash],
            role = row[role],
            unitId = row[unitId],
            expiresAt = row[expiresAt],
            maxUses = row[maxUses],
            uses = row[uses],
            revokedAt = row[revokedAt],
            createdByMemberId = row[createdByMemberId],
            createdAt = row[createdAt],
        )
}
