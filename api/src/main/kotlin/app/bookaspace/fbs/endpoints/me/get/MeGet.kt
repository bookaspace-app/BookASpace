@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.fbs.endpoints.me.get

import app.bookaspace.fbs.data.CultureOrder
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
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
fun registerMeGet(r: Routes) {
    r.clerk {
        get("/Me") { me() }
    }
}

private suspend fun EndpointContext<NoRequest>.me() {
    val account = currentAccount() ?: return sendUnauthorized()

    val members = core.db.select(TenantMembers, "WHERE UserId = ? AND Status <> ?", account.id, MemberStatus.Removed)
    val tenantIds = members.map { it.tenantId }.distinct()
    val tenants =
        if (tenantIds.isEmpty()) emptyMap() else core.db.select(Tenants, "WHERE Id IN (?)", tenantIds).associateBy { it.id }

    sendOk(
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
