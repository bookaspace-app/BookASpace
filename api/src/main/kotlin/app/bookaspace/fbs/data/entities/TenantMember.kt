package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.IntEnum
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable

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
