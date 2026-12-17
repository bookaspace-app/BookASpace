package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.IntEnum
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText
import app.bookaspace.fbs.data.intEnum

/**
 * Someone who belongs to a tenant, and the one bookings are made by. Until they sign in with an
 * account of their own [userId] is empty, which is how existing members are carried over.
 */
data class TenantMember(
    val id: UUID,
    val tenantId: UUID,
    /** The account they sign in with, once there is one. */
    val userId: UUID? = null,
    val displayName: String,
    /** In E.164 form, such as +6591234567. Members can be reached, and until they have an account found, by it. */
    val phone: String? = null,
    val unitId: UUID? = null,
    val role: MemberRole = MemberRole.Member,
    /** Whose bookings they hear about on Telegram. */
    val notificationScope: NotificationScope = NotificationScope.None,
    val status: MemberStatus = MemberStatus.Active,
    /** The Telegram chat linked to the phone number, from before members had accounts. */
    val legacyChatId: String? = null,
    val createdAt: Instant = Instant.now(),
)

/** In JSON, by the names of its members. */
@Serializable
enum class MemberRole(override val value: Int) : IntEnum {
    Member(1),
    Admin(2),
}

/** In JSON, by the names of its members. */
@Serializable
enum class NotificationScope(override val value: Int) : IntEnum {
    None(0),
    Unit(1),
    All(2),
}

/** In JSON, by the names of its members. */
@Serializable
enum class MemberStatus(override val value: Int) : IntEnum {
    Active(1),
    Pending(2),
    Unclaimed(3),
    Removed(4),
}

object TenantMembers : Table("TenantMember") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val userId = uuidText("UserId").nullable()
    val displayName = varchar("DisplayName", 200)
    val phone = varchar("Phone", 32).nullable()
    val unitId = uuidText("UnitId").nullable()
    val role = intEnum<MemberRole>("Role")
    val notificationScope = intEnum<NotificationScope>("NotificationScope")
    val status = intEnum<MemberStatus>("Status")
    val legacyChatId = varchar("LegacyChatId", 32).nullable()
    val createdAt = instant("CreatedAt")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_TenantMember_TenantId_Phone", tenantId, phone)
        uniqueIndex("UX_TenantMember_TenantId_UserId", tenantId, userId)
        index("IX_TenantMember_UserId", false, userId)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: TenantMember) {
        this[TenantMembers.id] = e.id
        this[TenantMembers.tenantId] = e.tenantId
        this[TenantMembers.userId] = e.userId
        this[TenantMembers.displayName] = e.displayName
        this[TenantMembers.phone] = e.phone
        this[TenantMembers.unitId] = e.unitId
        this[TenantMembers.role] = e.role
        this[TenantMembers.notificationScope] = e.notificationScope
        this[TenantMembers.status] = e.status
        this[TenantMembers.legacyChatId] = e.legacyChatId
        this[TenantMembers.createdAt] = e.createdAt
    }

    fun insert(e: TenantMember) = insert { it.from(e) }
}

fun ResultRow.toTenantMember() =
    TenantMember(
        id = this[TenantMembers.id],
        tenantId = this[TenantMembers.tenantId],
        userId = this[TenantMembers.userId],
        displayName = this[TenantMembers.displayName],
        phone = this[TenantMembers.phone],
        unitId = this[TenantMembers.unitId],
        role = this[TenantMembers.role],
        notificationScope = this[TenantMembers.notificationScope],
        status = this[TenantMembers.status],
        legacyChatId = this[TenantMembers.legacyChatId],
        createdAt = this[TenantMembers.createdAt],
    )
