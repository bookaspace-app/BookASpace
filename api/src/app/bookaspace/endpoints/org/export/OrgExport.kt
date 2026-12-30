@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.endpoints.org.export

import app.bookaspace.app.CoreServices
import app.bookaspace.audit.AuditEntry
import app.bookaspace.bookings.Booking
import app.bookaspace.http.RateLimitPolicies
import app.bookaspace.json.InstantSerializer
import app.bookaspace.json.UuidSerializer
import app.bookaspace.members.Invite
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.ratelimiting.limited
import app.bookaspace.tenancy.adminOnly
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpHeaders
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("OrgExportGetResponse")
class ExportResponse(
    val generatedAt: Instant,
    val organization: OrganizationData,
    val teams: List<TeamData>,
    val facilities: List<FacilityData>,
    val members: List<MemberData>,
    /** Every booking there has been, cancelled ones included. */
    val bookings: List<BookingData>,
    /** What has been made, without the links themselves: only a hash of each is kept, and it can't be used to join. */
    val invites: List<InviteData>,
    val history: List<AuditData>,
)

@Serializable
@JsonSchema.Title("OrgExportGetOrganizationData")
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
@JsonSchema.Title("OrgExportGetTeamData")
class TeamData(val id: UUID, val name: String)

@Serializable
@JsonSchema.Title("OrgExportGetFacilityData")
class FacilityData(val id: UUID, val name: String, val category: String? = null, val availableToAll: Boolean, val teamIds: List<UUID>)

@Serializable
@JsonSchema.Title("OrgExportGetMemberData")
class MemberData(
    val id: UUID,
    val displayName: String,
    val phone: String? = null,
    val teamId: UUID? = null,
    val role: MemberRole,
    val status: MemberStatus,
    val notificationScope: NotificationScope,
    /** Whether they have signed in, and so have an account. */
    val hasAccount: Boolean,
    val createdAt: Instant,
)

@Serializable
@JsonSchema.Title("OrgExportGetBookingData")
class BookingData(
    val id: UUID,
    val facilityId: UUID,
    val start: Instant,
    val end: Instant,
    val title: String,
    val description: String? = null,
    val contactName: String? = null,
    val contactPhone: String? = null,
    val bookedByMemberId: UUID,
    val updatedByMemberId: UUID? = null,
    val teamId: UUID? = null,
    val batchId: UUID? = null,
    val revision: Int,
    val createdAt: Instant,
    val updatedAt: Instant,
    val cancelledAt: Instant? = null,
    val cancelledByMemberId: UUID? = null,
) {
    companion object {
        /** The one place that says where `updatedByMemberId` and `cancelledByMemberId` come from. */
        fun of(b: Booking) =
            BookingData(
                id = b.id, facilityId = b.facilityId, start = b.startsAt, end = b.endsAt, title = b.title, description = b.description, contactName = b.contactName,
                contactPhone = b.contactPhone, bookedByMemberId = b.bookedByMemberId, updatedByMemberId = b.updatedByMemberId, teamId = b.teamId, batchId = b.batchId,
                revision = b.revision, createdAt = b.createdAt, updatedAt = b.updatedAt, cancelledAt = b.cancelledAt, cancelledByMemberId = b.cancelledByMemberId,
            )
    }
}

@Serializable
@JsonSchema.Title("OrgExportGetInviteData")
class InviteData(
    val id: UUID,
    val role: MemberRole,
    val teamId: UUID? = null,
    val expiresAt: Instant,
    val maxUses: Int,
    val uses: Int,
    val revokedAt: Instant? = null,
    val createdAt: Instant,
)

@Serializable
@JsonSchema.Title("OrgExportGetAuditData")
class AuditData(
    val at: Instant,
    val actorMemberId: UUID? = null,
    val action: String,
    val summary: String,
    val targetType: String? = null,
    val targetId: UUID? = null,
)

/**
 * `GET /t/{slug}/export`: a copy of everything an organisation has, to keep, for its admins: who is in it, and every booking. It is the organisation's own,
 * and it is limited and written in its history, as it has the phone numbers of everyone in it.
 */
fun Route.orgExportRoutes(core: CoreServices) {
    tenantRoutes(core) {
        adminOnly {
            limited(RateLimitPolicies.EXPORT) {
                get("/export") {
                    val context = call.tenantContext
                    val tenant = context.tenant
                    val tenantId = tenant.id
                    val repos = core.repos

                    val teams = repos.tenants.teams(tenantId)
                    val facilities = repos.facilities.ofTenant(tenantId)
                    val members = repos.members.ofTenant(tenantId)
                    val bookings = repos.bookings.ofTenant(tenantId)
                    val invites = repos.members.invites(tenantId).sortedBy { it.createdAt }
                    val history = repos.audit.ofTenant(tenantId)

                    // Taking a copy of everybody's phone numbers is something to be able to see was done, and by whom
                    core.audit.write(tenantId, context.member.id, "tenant.exported", "Downloaded a copy of the organisation's data.", "tenant", tenantId)

                    call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${tenant.slug}-data.json\"")
                    call.respond(
                        ExportResponse(
                            generatedAt = core.clock.instant(),
                            organization =
                                OrganizationData(
                                    tenant.slug, tenant.name, tenant.timeZone, tenant.defaultCountryCode, tenant.slotMinutes, tenant.requiresApproval, tenant.createdAt,
                                ),
                            teams = teams.map { TeamData(it.id, it.name) },
                            facilities = facilities.map { FacilityData(it.id, it.name, it.category, it.isAvailableToAll, it.teamIds.toList()) },
                            members =
                                members.map {
                                    MemberData(it.id, it.displayName, it.phone, it.teamId, it.role, it.status, it.notificationScope, it.accountId != null, it.createdAt)
                                },
                            bookings = bookings.map(BookingData::of),
                            invites = invites.map { it.toData() },
                            history = history.map { it.toData() },
                        ),
                    )
                }
            }
        }
    }
}

private fun Invite.toData() = InviteData(id, role, teamId, expiresAt, maxUses, uses, revokedAt, createdAt)

private fun AuditEntry.toData() = AuditData(occurredAt, actorMemberId, action, summary, targetType, targetId)
