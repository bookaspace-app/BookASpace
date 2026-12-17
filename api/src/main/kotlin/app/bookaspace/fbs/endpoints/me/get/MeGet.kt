@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.fbs.endpoints.me.get

import app.bookaspace.fbs.data.CultureOrder
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.toTenantMember
import app.bookaspace.fbs.data.entities.toTenant
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.tenancy.clerkRoutes
import app.bookaspace.fbs.tenancy.currentAccount
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.selectAll
import app.bookaspace.fbs.json.InstantSerializer
import app.bookaspace.fbs.json.UuidSerializer
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class Response(
    val id: UUID,
    val name: String?,
    val email: String?,
    /** The organisations they belong to, or have asked to. */
    val memberships: List<Membership>,
)

@Serializable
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

/** `GET /Me`: who is signed in, and which organisations they are in: what the app needs to decide where to take them. */
fun Route.meRoutes(core: CoreServices) {
    clerkRoutes(core) {
        get("/Me") {
            val account = call.currentAccount(core).get() ?: return@get call.respond(HttpStatusCode.Unauthorized)

            val (members, tenants) =
                core.db.transaction {
                    val members = TenantMembers.selectAll().where { (TenantMembers.userId eq account.id) and (TenantMembers.status neq MemberStatus.Removed) }.map { it.toTenantMember() }
                    val ids = members.map { it.tenantId }.distinct()
                    val tenants = if (ids.isEmpty()) emptyMap() else Tenants.selectAll().where { Tenants.id inList ids }.map { it.toTenant() }.associateBy { it.id }
                    members to tenants
                }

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
                        .sortedWith(compareBy(CultureOrder.comparator) { it.tenantName }),
                ),
            )
        }
    }
}
