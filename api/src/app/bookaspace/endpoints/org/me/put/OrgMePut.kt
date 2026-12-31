package app.bookaspace.endpoints.org.me.put

import app.bookaspace.app.CoreServices
import app.bookaspace.endpoints.org.get.OrgMe
import app.bookaspace.http.Rules
import app.bookaspace.http.putJson
import app.bookaspace.members.MemberStatus
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable

@Serializable
class MePutRequest(
    /** What they are called in the organisation. While it is the name on their account, it changes when that does. */
    val displayName: String = "",
)

private val requestRules: Rules<MePutRequest> = { check(it.displayName.trim().length in 1..200, "displayName", "The name has to be between 1 and 200 characters.") }

/**
 * `PUT /t/{slug}/me`: changes what the caller is called in the organisation, which is what everyone in it sees. Calling themselves by the name on
 * their account again has it follow that name once more.
 */
fun Route.orgMePutRoutes(core: CoreServices) {
    tenantRoutes(core) {
        putJson<MePutRequest>("/me", requestRules) { request ->
            val context = call.tenantContext
            val displayName = request.displayName.trim()
            val renamed =
                core.db.transaction(retry = true) {
                    // Read again, and held: an admin may have removed them, or changed what they are, since the request was let in, and saving what was read then
                    // would undo it
                    val member = core.repos.members.lock(context.tenant.id, context.member.id)?.takeIf { it.status == MemberStatus.Active } ?: return@transaction null
                    if (displayName == member.displayName) return@transaction member

                    val after = member.copy(displayName = displayName, updatedAt = core.clock.instant())
                    core.repos.members.save(after)
                    core.audit.write(after.tenantId, after.id, "member.renamed", "Changed their name.", "member", after.id)
                    after
                }

            if (renamed == null) call.respond(HttpStatusCode.NotFound) else call.respond(OrgMe.of(renamed))
        }
    }
}
