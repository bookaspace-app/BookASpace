@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.fbs.endpoints.org.export

import app.bookaspace.fbs.data.entities.AuditEntries
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.TenantInvites
import app.bookaspace.fbs.data.entities.TenantMembers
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
class ExportResponse(
    val generatedAt: Instant,
    val organization: OrganizationData,
    val units: List<UnitData>,
    val facilities: List<FacilityData>,
    val members: List<MemberData>,
    /** Every booking there has been, cancelled ones included. */
    val bookings: List<BookingData>,
    /** What has been made, without the links themselves: only a hash of each is kept, and it can't be used to join. */
    val invites: List<InviteData>,
    val history: List<AuditData>,
)

@Serializable
class OrganizationData(
    val slug: String,
    val name: String,
    val timeZone: String,
    val defaultCountryCode: String,
    val slotMinutes: Int,
    val requireApproval: Boolean,
    val createdAt: Instant,
)

@Serializable
class UnitData(val id: UUID, val name: String)

@Serializable
class FacilityData(val id: UUID, val name: String, val group: String? = null, val availableToAll: Boolean, val unitIds: List<UUID>)

@Serializable
class MemberData(
    val id: UUID,
    val displayName: String,
    val phone: String? = null,
    val unitId: UUID? = null,
    val role: MemberRole,
    val status: MemberStatus,
    val notificationScope: NotificationScope,
    /** Whether they have signed in, and so have an account. */
    val hasAccount: Boolean,
    val createdAt: Instant,
)

@Serializable
class BookingData(
    val id: UUID,
    val facilityId: UUID,
    val start: Instant,
    val end: Instant,
    val conduct: String,
    val description: String? = null,
    val pocName: String? = null,
    val pocPhone: String? = null,
    val bookedByMemberId: UUID,
    val updatedByMemberId: UUID? = null,
    val unitId: UUID? = null,
    val batchId: UUID? = null,
    val revision: Int,
    val createdAt: Instant,
    val updatedAt: Instant,
    val cancelledAt: Instant? = null,
    val cancelledByMemberId: UUID? = null,
)

@Serializable
class InviteData(
    val id: UUID,
    val role: MemberRole,
    val unitId: UUID? = null,
    val expiresAt: Instant,
    val maxUses: Int,
    val uses: Int,
    val revokedAt: Instant? = null,
    val createdAt: Instant,
)

@Serializable
class AuditData(
    val at: Instant,
    val actorMemberId: UUID? = null,
    val action: String,
    val summary: String,
    val targetType: String? = null,
    val targetId: UUID? = null,
)

/** `GET /t/{slug}/Export` */
fun registerOrgExport(r: Routes) {
    r.tenant {
        admin {
            get("/Export", policy = RateLimitPolicies.EXPORT) { exportOrganization() }
        }
    }
}

/**
 * A copy of everything an organisation has, to keep, for its admins: who is in it, and every booking. It is the organisation's own,
 * and it is limited and written in its history, as it has the phone numbers of everyone in it.
 */
private suspend fun EndpointContext<NoRequest>.exportOrganization() {
    val tenant = tenant
    val tenantId = tenant.id
    val db = core.db

    val units = db.select(Units, "WHERE TenantId = ? ORDER BY Name", tenantId)
    val facilities = db.select(Facilities, "WHERE TenantId = ? ORDER BY Name", tenantId)
    val access = db.select(FacilityUnitAccesses, "WHERE TenantId = ?", tenantId).groupBy({ it.facilityId }, { it.unitId })
    val members = db.select(TenantMembers, "WHERE TenantId = ? ORDER BY DisplayName", tenantId)
    val bookings = db.select(Bookings, "WHERE TenantId = ? ORDER BY StartUtc, Id", tenantId)
    val invites = db.select(TenantInvites, "WHERE TenantId = ? ORDER BY CreatedAt", tenantId)
    val history = db.select(AuditEntries, "WHERE TenantId = ? ORDER BY At", tenantId)

    // Taking a copy of everybody's phone numbers is something to be able to see was done, and by whom
    core.audit.write(tenantId, member.id, "tenant.exported", "Downloaded a copy of the organisation's data.", "tenant", tenantId)

    setHeader("Content-Disposition", "attachment; filename=\"${tenant.slug}-data.json\"")
    sendOk(
        ExportResponse(
            generatedAt = core.clock.instant(),
            organization =
                OrganizationData(
                    tenant.slug,
                    tenant.name,
                    tenant.timeZone,
                    tenant.defaultCountryCode,
                    tenant.slotMinutes,
                    tenant.requireApproval,
                    tenant.createdAt,
                ),
            units = units.map { UnitData(it.id, it.name) },
            facilities = facilities.map { FacilityData(it.id, it.name, it.group, it.availableToAll, access[it.id] ?: emptyList()) },
            members =
                members.map {
                    MemberData(it.id, it.displayName, it.phone, it.unitId, it.role, it.status, it.notificationScope, it.userId != null, it.createdAt)
                },
            bookings =
                bookings.map {
                    BookingData(
                        id = it.id,
                        facilityId = it.facilityId,
                        start = it.startUtc,
                        end = it.endUtc,
                        conduct = it.conduct,
                        description = it.description,
                        pocName = it.pocName,
                        pocPhone = it.pocPhone,
                        bookedByMemberId = it.bookedByMemberId,
                        updatedByMemberId = it.updatedByMemberId,
                        unitId = it.unitId,
                        batchId = it.batchId,
                        revision = it.revision,
                        createdAt = it.createdAt,
                        updatedAt = it.updatedAt,
                        cancelledAt = it.cancelledAt,
                        cancelledByMemberId = it.cancelledByMemberId,
                    )
                },
            invites = invites.map { InviteData(it.id, it.role, it.unitId, it.expiresAt, it.maxUses, it.uses, it.revokedAt, it.createdAt) },
            history = history.map { AuditData(it.at, it.actorMemberId, it.action, it.summary, it.targetType, it.targetId) },
        ),
    )
}
