@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.endpoints.me.get

import app.bookaspace.app.CoreServices
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.tenancy.clerkRoutes
import app.bookaspace.tenancy.currentAccount
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import app.bookaspace.json.InstantSerializer
import app.bookaspace.json.UuidSerializer
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("MeGetResponse")
class Response(
    val id: UUID,
    val name: String?,
    val email: String?,
    /** The organisations they belong to, or have asked to. */
    val memberships: List<Membership>,
)

@Serializable
@JsonSchema.Title("MeGetMembership")
class Membership(
    val tenantSlug: String,
    val tenantName: String,
    val role: MemberRole,
    val status: MemberStatus,
    val displayName: String,
    /** Whether the organisation can be used: it can't be if it is suspended, or is to be deleted. */
    val tenantStatus: TenantStatus,
    /** When it is deleted for good, if it is to be. Its admins can restore it until then. */
    val deleteAfter: Instant?,
)

/** `GET /me`: who is signed in, and which organisations they are in: what the app needs to decide where to take them. */
fun Route.meRoutes(core: CoreServices) {
    clerkRoutes(core) {
        get("/me") {
            val account = call.currentAccount(core).get() ?: return@get call.respond(HttpStatusCode.Unauthorized)

            val members = core.repos.members.ofAccount(account.id).filter { it.status != MemberStatus.Removed }
            val tenants = core.repos.tenants.findAll(members.map { it.tenantId }).associateBy { it.id }

            call.respond(
                Response(
                    account.id,
                    account.name,
                    account.email,
                    members
                        .filter { tenants.containsKey(it.tenantId) }
                        .map { m ->
                            val tenant = tenants.getValue(m.tenantId)
                            Membership(
                                tenant.slug,
                                tenant.name,
                                m.role,
                                m.status,
                                m.displayName,
                                tenant.status,
                                if (tenant.status == TenantStatus.PendingDeletion) tenant.deleteAfter else null,
                            )
                        }
                        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.tenantName }),
                ),
            )
        }
    }
}
