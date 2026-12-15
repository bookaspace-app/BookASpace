package app.bookaspace.fbs.endpoints.org.me.put

import app.bookaspace.fbs.endpoints.org.get.OrgMe
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.tenancy.MemberNames
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Me.Put.Request")
class MePutRequest(
    /** What they are called in the organisation. While it is the name on their account, it changes when that does. */
    var displayName: String = "",
)

private val requestValidator = validator<MePutRequest> {
    ruleFor("displayName", { it.displayName }) {
        must { it.trim().length in 1..MemberNames.MAX_LENGTH }.withMessage("The name has to be between 1 and 200 characters.")
    }
}

fun registerOrgMePut(r: Routes) {
    r.tenant {
        put<MePutRequest>("/Me", requestValidator) { renameMe() }
    }
}

/**
 * Changes what the caller is called in the organisation, which is what everyone in it sees. Calling themselves by the name on
 * their account again has it follow that name once more (see [MemberNames]).
 */
private suspend fun EndpointContext<MePutRequest>.renameMe() {
    val tenantId = tenant.id
    val id = member.id
    val displayName = req.displayName.trim()
    if (displayName != member.displayName) {
        core.db.execute("UPDATE TenantMember SET DisplayName = ? WHERE Id = ? AND TenantId = ?", displayName, id, tenantId)
        core.audit.write(tenantId, id, "member.renamed", "Changed their name.", "member", id)
    }

    sendOk(OrgMe.of(member, displayName))
}
