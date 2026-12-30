@file:UseSerializers(InstantSerializer::class)

package app.bookaspace.endpoints.claims

import app.bookaspace.claims.MemberClaims
import app.bookaspace.http.RateLimitPolicies
import app.bookaspace.json.InstantSerializer
import app.bookaspace.ratelimiting.limited
import app.bookaspace.tenancy.clerkRoutes
import app.bookaspace.tenancy.currentAccount
import app.bookaspace.app.CoreServices
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("ClaimsBySlugGetResponse")
class GetResponse(val organizationName: String)

@Serializable
@JsonSchema.Title("ClaimsBySlugStartPostResponse")
class StartResponse(
    /** `https://t.me/<bot>?start=claim_<token>`. It has to be opened from the Telegram account that their phone number sign-in codes were sent to. */
    val url: String,
    val expiresAt: Instant,
)

/**
 * Claiming an imported member (see `MemberClaims`), `/claims/{slug}`: anyone signed in with Clerk, as often as the join limit allows. Any reason they can't
 * (no such organisation, claiming turned off, already a member) is the same 404.
 */
fun Route.claimRoutes(core: CoreServices, claims: MemberClaims) {
    clerkRoutes(core) {
        limited(RateLimitPolicies.JOIN) {
            get("/claims/{slug}") {
                val account = call.currentAccount(core).get() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val tenant = claims.claimable(call.parameters["slug"].orEmpty(), account.id) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(GetResponse(tenant.name))
            }

            // Works once, for 10 minutes, and replaces any link they had for this organisation
            post("/claims/{slug}/start") {
                val account = call.currentAccount(core).get() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val tenant = claims.claimable(call.parameters["slug"].orEmpty(), account.id) ?: return@post call.respond(HttpStatusCode.NotFound)
                val started = claims.start(account.id, tenant)
                call.respond(StartResponse(started.url, started.expiresAt))
            }
        }
    }
}
