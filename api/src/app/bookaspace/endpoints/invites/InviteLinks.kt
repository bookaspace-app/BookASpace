@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.invites

import app.bookaspace.app.CoreServices
import app.bookaspace.data.isDuplicate
import app.bookaspace.http.RateLimitPolicies
import app.bookaspace.http.Refusal
import app.bookaspace.http.postJson
import app.bookaspace.http.Rules
import app.bookaspace.json.UuidSerializer
import app.bookaspace.members.Member
import app.bookaspace.members.MemberStatus
import app.bookaspace.openapi.refuses
import app.bookaspace.openapi.responds
import app.bookaspace.ratelimiting.limited
import app.bookaspace.telemetry.tags
import app.bookaspace.tenancy.InviteTokens
import app.bookaspace.tenancy.clerkRoutes
import app.bookaspace.tenancy.currentAccount
import app.bookaspace.tenants.Tenant
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("InvitesByTokenGetResponse")
class GetResponse(
    val organizationName: String,
    /** Whether they will wait for an admin to let them in. */
    val requiresApproval: Boolean,
)

@Serializable
@JsonSchema.Title("InvitesByTokenAcceptPostRequest")
class AcceptRequest(
    /** What they are called in the organisation. Their name with Clerk if left out. */
    val displayName: String? = null,
)

@Serializable
@JsonSchema.Title("InvitesByTokenAcceptPostResponse")
class AcceptResponse(
    val slug: String,
    val organizationName: String,
    /** `Pending` until an admin lets them in, or `Active`. */
    val status: MemberStatus,
)

private val acceptRules: Rules<AcceptRequest> = { maxLength("displayName", it.displayName, 200) }

private enum class Joined { Yes, NoUsesLeft, AlreadyMember }

/** Looking at a link, and joining with it, `/invites/{token}`: anyone signed in with Clerk, and as often as the join limit allows. */
fun Route.inviteLinkRoutes(core: CoreServices) {
    val members = core.repos.members
    val tenants = core.repos.tenants

    fun count(outcome: String) = core.metrics.invitesUsed.add(1, tags("outcome" to outcome))

    fun placeOf(tenant: Tenant, member: Member): AcceptResponse {
        if (member.status == MemberStatus.Removed) {
            throw Refusal(403, "removed", "An admin removed you from this organization, so only an admin can let you back in.")
        }
        return AcceptResponse(tenant.slug, tenant.name, member.status)
    }

    clerkRoutes(core) {
        limited(RateLimitPolicies.JOIN) {
            // What a link is for, so somebody can see where they are joining before they do. A link that doesn't work, for whatever reason, is not found, so they
            // can't be told apart.
            get("/invites/{token}") {
                if (call.currentAccount(core).get() == null) return@get call.respond(HttpStatusCode.Unauthorized)

                val invite = members.findInviteByTokenHash(InviteTokens.hash(call.parameters["token"].orEmpty()))?.takeIf { it.isUsable(core.clock.instant()) }
                val tenant = invite?.let { tenants.find(it.tenantId) }?.takeIf { it.isActive } ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(GetResponse(tenant.name, tenant.requiresApproval))
            }

            // Somebody who is in already, or waiting, is told how things stand and nothing is used; somebody an admin has removed can't join again with a link, only
            // be let back in by an admin.
            postJson<AcceptRequest>("/invites/{token}/accept", acceptRules) { request ->
                val account = call.currentAccount(core).get() ?: return@postJson call.respond(HttpStatusCode.Unauthorized)

                val invite = members.findInviteByTokenHash(InviteTokens.hash(call.parameters["token"].orEmpty()))
                val tenant = invite?.let { tenants.find(it.tenantId) }?.takeIf { it.isActive }
                if (invite == null || tenant == null) {
                    count("not_found")
                    return@postJson call.respond(HttpStatusCode.NotFound)
                }

                members.findByAccount(tenant.id, account.id)?.let {
                    count("already_in")
                    return@postJson call.respond(placeOf(tenant, it))
                }

                val now = core.clock.instant()
                if (!invite.isUsable(now)) {
                    count("unusable")
                    return@postJson call.respond(HttpStatusCode.NotFound)
                }

                core.quotas.checkMember(tenant.id)?.let {
                    count("full")
                    throw Refusal(403, it.code, it.reason)
                }

                val member =
                    Member(
                        id = UUID.randomUUID(),
                        tenantId = tenant.id,
                        accountId = account.id,
                        displayName = if (request.displayName.isNullOrBlank()) account.memberName ?: "Member" else request.displayName.trim(),
                        teamId = invite.teamId,
                        role = invite.role,
                        status = if (tenant.requiresApproval) MemberStatus.Pending else MemberStatus.Active,
                        createdAt = now,
                    )

                val joined =
                    try {
                        core.db.transaction(retry = true) {
                            // The use is counted under a lock on the invite, so however many are joining at the same moment, no more than the link allows get in
                            if (!members.useInvite(invite.id, now)) return@transaction Joined.NoUsesLeft

                            members.insert(member)
                            core.audit.write(
                                tenant.id,
                                member.id,
                                "member.joined",
                                if (member.status == MemberStatus.Pending) "Joined with an invite link, and is waiting to be let in." else "Joined with an invite link.",
                                "member",
                                member.id,
                            )
                            Joined.Yes
                        }
                    } catch (e: Exception) {
                        if (!e.isDuplicate()) throw e
                        // The same person joining twice at the same moment: the other went first, and used the only use
                        Joined.AlreadyMember
                    }

                when (joined) {
                    Joined.NoUsesLeft -> {
                        // Somebody else took the last use at the same moment
                        count("unusable")
                        call.respond(HttpStatusCode.NotFound)
                    }
                    Joined.AlreadyMember -> {
                        count("already_in")
                        call.respond(placeOf(tenant, members.findByAccount(tenant.id, account.id) ?: member))
                    }
                    Joined.Yes -> {
                        count(if (member.status == MemberStatus.Pending) "waiting" else "joined")
                        call.respond(placeOf(tenant, member))
                    }
                }
            }.refuses(HttpStatusCode.Forbidden, "An admin removed them, or the organisation is full").responds<AcceptResponse>()
        }
    }
}
