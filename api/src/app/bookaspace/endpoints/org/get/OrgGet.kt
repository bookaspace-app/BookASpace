@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.org.get

import app.bookaspace.app.CoreServices
import app.bookaspace.json.UuidSerializer
import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.members.NotificationScope
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("OrgGetResponse")
class OrgResponse(
    val slug: String,
    val name: String,
    val timeZone: String,
    val defaultCountryCode: String,
    val slotMinutes: Int,
    val me: OrgMe,
)

/** Who the caller is in the organisation, which `PUT /t/{slug}/me` answers with as well. */
@Serializable
@JsonSchema.Title("OrgGetMe")
class OrgMe(
    val memberId: UUID,
    val displayName: String,
    val role: MemberRole,
    val notificationScope: NotificationScope,
    val phone: String? = null,
) {
    companion object {
        fun of(member: Member) = OrgMe(member.id, member.displayName, member.role, member.notificationScope, member.phone)
    }
}

/** `GET /t/{slug}`: the organisation, and who the caller is in it. */
fun Route.orgGetRoutes(core: CoreServices) {
    tenantRoutes(core) {
        get("") {
            val context = call.tenantContext
            val t = context.tenant
            call.respond(OrgResponse(t.slug, t.name, t.timeZone, t.defaultCountryCode, t.slotMinutes, OrgMe.of(context.member)))
        }
    }
}
