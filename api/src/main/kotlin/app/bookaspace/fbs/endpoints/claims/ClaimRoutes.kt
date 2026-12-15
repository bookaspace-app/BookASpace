@file:UseSerializers(InstantSerializer::class)

package app.bookaspace.fbs.endpoints.claims

import app.bookaspace.fbs.claims.MemberClaims
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.RateLimitPolicies
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.json.InstantSerializer
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Claims.BySlug.Get.Request")
class GetRequest(var slug: String = "")

@Serializable
class GetResponse(val organizationName: String)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Claims.BySlug.Start.Post.Request")
class StartRequest(var slug: String = "")

@Serializable
class StartResponse(
    /** `https://t.me/<bot>?start=claim_<token>`. It has to be opened from the Telegram account the old version sent their login codes to. */
    val url: String,
    val expiresAt: Instant,
)

/** Claiming an imported member (see `MemberClaims`), `/Claims/{slug}`: anyone signed in with Clerk, as often as the join limit allows. */
fun registerClaims(r: Routes, claims: MemberClaims) {
    r.clerk {
        get<GetRequest>("/Claims/{slug}", policy = RateLimitPolicies.JOIN) { previewClaim(claims) }
        post<StartRequest>("/Claims/{slug}/Start", policy = RateLimitPolicies.JOIN) { startClaim(claims) }
    }
}

/**
 * Whether the signed-in user can claim an imported member in this organisation (see `MemberClaims`). Any reason
 * they can't (no such organisation, claiming turned off, already a member) is the same 404.
 */
private suspend fun EndpointContext<GetRequest>.previewClaim(claims: MemberClaims) {
    val account = currentAccount() ?: return sendUnauthorized()
    val tenant = claims.claimable(req.slug, account.id) ?: return sendNotFound()
    sendOk(GetResponse(tenant.name))
}

/**
 * Makes the Telegram link the user opens to claim their imported member (see `MemberClaims`). It works once, for 10
 * minutes, and replaces any link they had for this organisation. 404 when `GET /Claims/{slug}` would be.
 */
private suspend fun EndpointContext<StartRequest>.startClaim(claims: MemberClaims) {
    val account = currentAccount() ?: return sendUnauthorized()
    val tenant = claims.claimable(req.slug, account.id) ?: return sendNotFound()
    val started = claims.start(account.id, tenant)
    sendOk(StartResponse(started.url, started.expiresAt))
}
