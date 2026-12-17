package app.bookaspace.endpoints.org.get

import app.bookaspace.data.entities.MemberRole
import app.bookaspace.data.entities.NotificationScope
import app.bookaspace.data.entities.TenantMember
import app.bookaspace.http.EndpointContext
import app.bookaspace.http.NoRequest
import app.bookaspace.http.Routes
import app.bookaspace.json.UuidSerializer
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
class OrgResponse(
    val slug: String,
    val name: String,
    val timeZone: String,
    val defaultCountryCode: String,
    val slotMinutes: Int,
    val me: OrgMe,
)

/** Who the caller is in the organisation (`Org.Get.Me`, which `Org/Me/Put` answers with as well). */
@Serializable
class OrgMe(
    @Serializable(with = UuidSerializer::class) val memberId: UUID,
    val displayName: String,
    val role: MemberRole,
    val notificationScope: NotificationScope,
    val phone: String? = null,
) {
    companion object {
        fun of(member: TenantMember, displayName: String = member.displayName) =
            OrgMe(member.id, displayName, member.role, member.notificationScope, member.phone)
    }
}

/** `GET /t/{slug}`: the organisation, and who the caller is in it. */
fun registerOrgGet(r: Routes) {
    r.tenant {
        get("") { getOrg() }
    }
}

private suspend fun EndpointContext<NoRequest>.getOrg() {
    val t = tenant
    sendOk(OrgResponse(t.slug, t.name, t.timeZone, t.defaultCountryCode, t.slotMinutes, OrgMe.of(member)))
}
