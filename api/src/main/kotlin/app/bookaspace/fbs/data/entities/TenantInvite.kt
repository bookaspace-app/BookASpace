package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText
import app.bookaspace.fbs.data.intEnum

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

object TenantInvites : Table("TenantInvite") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val tokenHash = varchar("TokenHash", 64)
    val role = intEnum<MemberRole>("Role")
    val unitId = uuidText("UnitId").nullable()
    val expiresAt = instant("ExpiresAt")
    val maxUses = integer("MaxUses")
    val uses = integer("Uses")
    val revokedAt = instant("RevokedAt").nullable()
    val createdByMemberId = uuidText("CreatedByMemberId")
    val createdAt = instant("CreatedAt")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_TenantInvite_TokenHash", tokenHash)
        index("IX_TenantInvite_TenantId_CreatedAt", false, tenantId, createdAt)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: TenantInvite) {
        this[TenantInvites.id] = e.id
        this[TenantInvites.tenantId] = e.tenantId
        this[TenantInvites.tokenHash] = e.tokenHash
        this[TenantInvites.role] = e.role
        this[TenantInvites.unitId] = e.unitId
        this[TenantInvites.expiresAt] = e.expiresAt
        this[TenantInvites.maxUses] = e.maxUses
        this[TenantInvites.uses] = e.uses
        this[TenantInvites.revokedAt] = e.revokedAt
        this[TenantInvites.createdByMemberId] = e.createdByMemberId
        this[TenantInvites.createdAt] = e.createdAt
    }

    fun insert(e: TenantInvite) = insert { it.from(e) }
}

fun ResultRow.toTenantInvite() =
    TenantInvite(
        id = this[TenantInvites.id],
        tenantId = this[TenantInvites.tenantId],
        tokenHash = this[TenantInvites.tokenHash],
        role = this[TenantInvites.role],
        unitId = this[TenantInvites.unitId],
        expiresAt = this[TenantInvites.expiresAt],
        maxUses = this[TenantInvites.maxUses],
        uses = this[TenantInvites.uses],
        revokedAt = this[TenantInvites.revokedAt],
        createdByMemberId = this[TenantInvites.createdByMemberId],
        createdAt = this[TenantInvites.createdAt],
    )
