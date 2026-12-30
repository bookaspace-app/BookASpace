@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.endpoints.me.export.get

import app.bookaspace.accounts.Account
import app.bookaspace.data.Repositories
import app.bookaspace.json.InstantSerializer
import app.bookaspace.json.UuidSerializer
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import io.ktor.openapi.JsonSchema
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("MeExportGetResponse")
class Response(
    val generatedAt: Instant,
    val account: AccountData,
    val telegram: TelegramData,
    /** Every organisation they are in, or were in, or asked to be. */
    val memberships: List<MembershipData>,
    /** What they booked, in any of them, cancelled or not. */
    val bookings: List<BookingData>,
    /** What somebody else booked and they changed or cancelled: only what it was and when, as what it was for is theirs. */
    val othersBookingsTheyChanged: List<ChangeData>,
)

@Serializable
@JsonSchema.Title("MeExportGetAccountData")
class AccountData(val id: UUID, val name: String?, val email: String?, val createdAt: Instant)

@Serializable
@JsonSchema.Title("MeExportGetTelegramData")
class TelegramData(val linked: Boolean, val chatId: String?, val linkedAt: Instant?)

@Serializable
@JsonSchema.Title("MeExportGetMembershipData")
class MembershipData(
    val organizationSlug: String,
    val organizationName: String,
    val memberId: UUID,
    val displayName: String,
    val phone: String?,
    val teamName: String?,
    val role: MemberRole,
    val status: MemberStatus,
    val notificationScope: NotificationScope,
    val joinedAt: Instant,
)

@Serializable
@JsonSchema.Title("MeExportGetBookingData")
class BookingData(
    val organizationSlug: String,
    val id: UUID,
    val facility: String?,
    val start: Instant,
    val end: Instant,
    val title: String,
    val description: String?,
    val contactName: String?,
    val contactPhone: String?,
    val madeAt: Instant,
    val cancelledAt: Instant?,
)

@Serializable
@JsonSchema.Title("MeExportGetChangeData")
class ChangeData(
    val organizationSlug: String,
    val id: UUID,
    val facility: String?,
    val start: Instant,
    val end: Instant,
    /** `changed` or `cancelled`. */
    val what: String,
)

/**
 * Everything that is kept about the account, to keep: who they are here, the organisations they are in, and what they booked. A copy of it, as a file to
 * download, is theirs to ask for (`GET /me/export`).
 */
suspend fun exportOf(repos: Repositories, account: Account, generatedAt: Instant): Response =
    repos.db.transaction {
        val link = repos.telegram.findByAccount(account.id)
        val members = repos.members.ofAccount(account.id)
        val memberIds = members.map { it.id }
        val tenants = repos.tenants.findAll(members.map { it.tenantId }).associateBy { it.id }
        val teams = tenants.keys.flatMap { repos.tenants.teams(it) }.associate { it.id to it.name }
        val facilities = tenants.keys.flatMap { repos.facilities.ofTenant(it) }.associate { it.id to it.name }

        Response(
            generatedAt = generatedAt,
            account = AccountData(account.id, account.name, account.email, account.createdAt),
            telegram = TelegramData(link != null, link?.chatId, link?.linkedAt),
            memberships =
                members
                    .map { m ->
                        val tenant = tenants.getValue(m.tenantId)
                        MembershipData(tenant.slug, tenant.name, m.id, m.displayName, m.phone, m.teamId?.let { teams[it] }, m.role, m.status, m.notificationScope, m.createdAt)
                    }
                    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.organizationName }),
            bookings =
                repos.bookings.bookedBy(memberIds).map { b ->
                    BookingData(
                        tenants.getValue(b.tenantId).slug, b.id, facilities[b.facilityId], b.startsAt, b.endsAt, b.title, b.description, b.contactName, b.contactPhone,
                        b.createdAt, b.cancelledAt,
                    )
                },
            othersBookingsTheyChanged =
                repos.bookings.changedByOthers(memberIds).map { b ->
                    ChangeData(
                        tenants.getValue(b.tenantId).slug, b.id, facilities[b.facilityId], b.startsAt, b.endsAt,
                        if (b.cancelledByMemberId in memberIds) "cancelled" else "changed",
                    )
                },
        )
    }
