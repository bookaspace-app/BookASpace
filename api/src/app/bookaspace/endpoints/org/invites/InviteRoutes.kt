package app.bookaspace.endpoints.org.invites

import app.bookaspace.app.CoreServices
import app.bookaspace.endpoints.org.teams.requireTeams
import app.bookaspace.http.Refusal
import app.bookaspace.http.postJson
import app.bookaspace.http.uuid
import app.bookaspace.http.Rules
import app.bookaspace.members.Invite
import app.bookaspace.members.MemberRole
import app.bookaspace.openapi.responds
import app.bookaspace.tenancy.InviteTokens
import app.bookaspace.tenancy.adminOnly
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import java.time.temporal.ChronoUnit
import java.util.UUID

private val inviteRules: Rules<InviteRequest> = {
    between("expiresInDays", it.expiresInDays, 1, 30)
    between("maxUses", it.maxUses, 1, 100)
}

/** The invite links of an organisation, `/t/{slug}/invites`, which only its admins make, see and stop. */
fun Route.orgInviteRoutes(core: CoreServices) {
    val members = core.repos.members

    tenantRoutes(core) {
        adminOnly {
            // The latest 100, and whether each still works. The links themselves aren't kept, only shown when made.
            get("/invites") {
                val now = core.clock.instant()
                call.respond(members.invites(call.tenantContext.tenant.id).map { InviteResponse.from(it, now) })
            }

            // Whoever uses a link waits to be let in unless the organisation has turned that off, so a link that is shared further than it should be exposes nothing
            postJson<InviteRequest>("/invites", inviteRules) { request ->
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val now = core.clock.instant()
                core.repos.tenants.requireTeams(tenantId, listOfNotNull(request.teamId), "teamId")

                val limit = core.settings.limits.maxActiveInvites
                if (members.countUsableInvites(tenantId, now) >= limit) {
                    throw Refusal(403, "invite-limit", "There can be $limit invite links at a time. Revoke one that isn't needed.")
                }

                val token = InviteTokens.generate()
                val invite =
                    Invite(
                        id = UUID.randomUUID(),
                        tenantId = tenantId,
                        tokenHash = InviteTokens.hash(token),
                        role = request.role,
                        teamId = request.teamId,
                        expiresAt = now.plus(request.expiresInDays.toLong(), ChronoUnit.DAYS),
                        maxUses = request.maxUses,
                        createdByMemberId = context.member.id,
                        createdAt = now,
                    )
                val days = request.expiresInDays
                val people = request.maxUses
                core.db.transaction {
                    members.insertInvite(invite)
                    core.audit.write(
                        tenantId,
                        context.member.id,
                        "invite.created",
                        "Made an invite link to join as ${if (request.role == MemberRole.Admin) "an admin" else "a member"}, for $days ${if (days == 1) "day" else "days"} and up to $people ${if (people == 1) "person" else "people"}.",
                        "invite",
                        invite.id,
                    )
                }

                call.respond(HttpStatusCode.Created, MadeInviteResponse.from(token, invite, now))
            }.responds<MadeInviteResponse>(HttpStatusCode.Created)

            // Stops a link working. Those who joined with it stay. One that is already revoked keeps the time it was.
            delete("/invites/{id}") {
                val context = call.tenantContext
                val id = call.uuid("id")
                if (members.findInvite(context.tenant.id, id) == null) return@delete call.respond(HttpStatusCode.NotFound)
                core.db.transaction {
                    if (members.revokeInvite(context.tenant.id, id, core.clock.instant())) {
                        core.audit.write(context.tenant.id, context.member.id, "invite.stopped", "Stopped an invite link.", "invite", id)
                    }
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
