package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.IntEnum
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable

/** An organisation that uses the system, such as a unit. Everything else belongs to one. */
data class Tenant(
    val id: UUID,
    /** What identifies the tenant in URLs. Lower case letters, digits and hyphens. */
    val slug: String,
    val name: String,
    /** An IANA time zone. Times are stored in UTC and shown, and validated, in this one. */
    val timeZone: String = "Asia/Singapore",
    /** The calling code that phone numbers without one are taken to be in, without the plus. */
    val defaultCountryCode: String = "65",
    /** The length of the smallest bookable slot. Bookings start and end on these. */
    val slotMinutes: Int = 30,
    val status: TenantStatus = TenantStatus.Active,
    /** When it can be deleted for good, if an admin has asked for that: until then it can be restored. */
    val deleteAfter: Instant? = null,
    /**
     * Whether someone who joins with an invite waits for an admin to let them in. On unless the tenant chooses
     * otherwise, so a link that gets shared further than it should exposes nothing.
     */
    val requireApproval: Boolean = true,
    /**
     * Whether members imported from the old version can still claim their rows with a Clerk account (see
     * `Claims.MemberClaims`). The importer turns it on; admins turn it off about three months after
     * Cutover 2. It can never be turned back on from the app.
     */
    val legacyClaimEnabled: Boolean = false,
    /** Who made it, when someone signed up and created it. Empty when it was carried over from before. */
    val createdByUserId: UUID? = null,
    val createdAt: Instant = Instant.now(),
)

/** In JSON, by the names of its members. */
@Serializable
enum class TenantStatus(override val value: Int) : IntEnum {
    Active(1),
    Suspended(2),

    /** An admin asked for it to be deleted. It can't be used, and can be restored until [Tenant.deleteAfter] has passed and it has been purged. */
    PendingDeletion(3),
}
