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

object Tenants : Table("Tenant") {
    val id = uuidText("Id")
    val slug = varchar("Slug", 63)
    val name = varchar("Name", 200)
    val timeZone = varchar("TimeZone", 64)
    val defaultCountryCode = varchar("DefaultCountryCode", 4)
    val slotMinutes = integer("SlotMinutes")
    val status = intEnum<TenantStatus>("Status")
    val deleteAfter = instant("DeleteAfter").nullable()
    val requireApproval = bool("RequireApproval")
    val legacyClaimEnabled = bool("LegacyClaimEnabled")
    val createdByUserId = uuidText("CreatedByUserId").nullable()
    val createdAt = instant("CreatedAt")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_Tenant_Slug", slug)
        index("IX_Tenant_CreatedByUserId", false, createdByUserId)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: Tenant) {
        this[Tenants.id] = e.id
        this[Tenants.slug] = e.slug
        this[Tenants.name] = e.name
        this[Tenants.timeZone] = e.timeZone
        this[Tenants.defaultCountryCode] = e.defaultCountryCode
        this[Tenants.slotMinutes] = e.slotMinutes
        this[Tenants.status] = e.status
        this[Tenants.deleteAfter] = e.deleteAfter
        this[Tenants.requireApproval] = e.requireApproval
        this[Tenants.legacyClaimEnabled] = e.legacyClaimEnabled
        this[Tenants.createdByUserId] = e.createdByUserId
        this[Tenants.createdAt] = e.createdAt
    }

    fun insert(e: Tenant) = insert { it.from(e) }
}

fun ResultRow.toTenant() =
    Tenant(
        id = this[Tenants.id],
        slug = this[Tenants.slug],
        name = this[Tenants.name],
        timeZone = this[Tenants.timeZone],
        defaultCountryCode = this[Tenants.defaultCountryCode],
        slotMinutes = this[Tenants.slotMinutes],
        status = this[Tenants.status],
        deleteAfter = this[Tenants.deleteAfter],
        requireApproval = this[Tenants.requireApproval],
        legacyClaimEnabled = this[Tenants.legacyClaimEnabled],
        createdByUserId = this[Tenants.createdByUserId],
        createdAt = this[Tenants.createdAt],
    )
