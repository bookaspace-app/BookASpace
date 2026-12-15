@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.fbs.endpoints.me.export.get

import app.bookaspace.fbs.data.CultureOrder
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.TelegramLinks
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.data.entities.Units
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.RateLimitPolicies
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.json.InstantSerializer
import app.bookaspace.fbs.json.UuidSerializer
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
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
class AccountData(val id: UUID, val name: String?, val email: String?, val createdAt: Instant)

@Serializable
class TelegramData(val linked: Boolean, val chatId: String?, val linkedAt: Instant?)

@Serializable
class MembershipData(
    val organizationSlug: String,
    val organizationName: String,
    val memberId: UUID,
    val displayName: String,
    val phone: String?,
    val unit: String?,
    val role: MemberRole,
    val status: MemberStatus,
    val notificationScope: NotificationScope,
    val joinedAt: Instant,
)

@Serializable
class BookingData(
    val organizationSlug: String,
    val id: UUID,
    val facility: String?,
    val start: Instant,
    val end: Instant,
    val conduct: String,
    val description: String?,
    val pocName: String?,
    val pocPhone: String?,
    val madeAt: Instant,
    val cancelledAt: Instant?,
)

@Serializable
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
 * `GET /Me/Export`: everything that is kept about the person signed in, to keep: who they are here, the organisations they are in, and what they
 * booked. A copy of it, as a file to download, is theirs to ask for. It is limited, as it takes some finding.
 */
fun registerMeExportGet(r: Routes) {
    r.clerk {
        get("/Me/Export", policy = RateLimitPolicies.EXPORT) { exportMine() }
    }
}

private suspend fun EndpointContext<NoRequest>.exportMine() {
    val account = currentAccount() ?: return sendUnauthorized()
    val db = core.db

    val accountId = account.id
    val link = db.selectOne(TelegramLinks, "WHERE UserId = ?", accountId)
    val members = db.select(TenantMembers, "WHERE UserId = ?", accountId)
    val memberIds = members.map { it.id }
    val tenantIds = members.map { it.tenantId }.distinct()

    val tenants = if (tenantIds.isEmpty()) emptyMap() else db.select(Tenants, "WHERE Id IN (?)", tenantIds).associateBy { it.id }
    val units = if (tenantIds.isEmpty()) emptyMap() else db.select(Units, "WHERE TenantId IN (?)", tenantIds).associate { it.id to it.name }
    val facilities = if (tenantIds.isEmpty()) emptyMap() else db.select(Facilities, "WHERE TenantId IN (?)", tenantIds).associate { it.id to it.name }
    val made = if (memberIds.isEmpty()) emptyList() else db.select(Bookings, "WHERE BookedByMemberId IN (?) ORDER BY StartUtc", memberIds)
    val touched =
        if (memberIds.isEmpty()) {
            emptyList()
        } else {
            db.select(
                Bookings,
                "WHERE BookedByMemberId NOT IN (?) AND ((CancelledByMemberId IS NOT NULL AND CancelledByMemberId IN (?)) OR (UpdatedByMemberId IS NOT NULL AND UpdatedByMemberId IN (?))) ORDER BY StartUtc",
                memberIds,
                memberIds,
                memberIds,
            )
        }

    fun slugOf(tenantId: UUID): String = tenants[tenantId]?.slug ?: ""

    setHeader("Content-Disposition", "attachment; filename=\"my-data.json\"")
    sendOk(
        Response(
            generatedAt = Instant.now(),
            account = AccountData(account.id, account.name, account.email, account.createdAt),
            telegram = TelegramData(link?.chatId != null, link?.chatId, link?.linkedAt),
            memberships =
                members
                    .filter { tenants.containsKey(it.tenantId) }
                    .map { m ->
                        MembershipData(
                            organizationSlug = tenants.getValue(m.tenantId).slug,
                            organizationName = tenants.getValue(m.tenantId).name,
                            memberId = m.id,
                            displayName = m.displayName,
                            phone = m.phone,
                            unit = m.unitId?.let { units[it] },
                            role = m.role,
                            status = m.status,
                            notificationScope = m.notificationScope,
                            joinedAt = m.createdAt,
                        )
                    }
                    .sortedWith(compareBy(CultureOrder.comparator) { it.organizationName }),
            bookings =
                made.map { b ->
                    BookingData(
                        organizationSlug = slugOf(b.tenantId),
                        id = b.id,
                        facility = facilities[b.facilityId],
                        start = b.startUtc,
                        end = b.endUtc,
                        conduct = b.conduct,
                        description = b.description,
                        pocName = b.pocName,
                        pocPhone = b.pocPhone,
                        madeAt = b.createdAt,
                        cancelledAt = b.cancelledAt,
                    )
                },
            othersBookingsTheyChanged =
                touched.map { b ->
                    ChangeData(
                        organizationSlug = slugOf(b.tenantId),
                        id = b.id,
                        facility = facilities[b.facilityId],
                        start = b.startUtc,
                        end = b.endUtc,
                        what = if (b.cancelledByMemberId != null && memberIds.contains(b.cancelledByMemberId)) "cancelled" else "changed",
                    )
                },
        ),
    )
}
