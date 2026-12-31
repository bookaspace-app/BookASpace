package app.bookaspace.endpoints.org.members

import app.bookaspace.app.CoreServices
import app.bookaspace.data.isDuplicate
import app.bookaspace.endpoints.claims.claimRoutes
import app.bookaspace.endpoints.invites.inviteLinkRoutes
import app.bookaspace.endpoints.org.invites.orgInviteRoutes
import app.bookaspace.endpoints.org.teams.requireTeams
import app.bookaspace.http.Refusal
import app.bookaspace.http.Rules
import app.bookaspace.http.postJson
import app.bookaspace.http.putJson
import app.bookaspace.http.uuid
import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.tenancy.MemberPhones
import app.bookaspace.tenancy.adminOnly
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.util.UUID

private val changeRules: Rules<MemberRequest> = { nameRule(it) }

private val addRules: Rules<MemberRequest> = {
    nameRule(it)
    check(!it.phone.isNullOrBlank(), "phone", "A phone number is needed, as it is how they are found when they sign in.")
}

/**
 * The people of an organisation and how they join it: `/t/{slug}/members` (its admins manage them), `/t/{slug}/invites` (its admins make, see and stop invite
 * links), `/invites/{token}` (looking at a link and joining with it) and `/claims/{slug}` (taking over a place from before accounts).
 */
fun Route.membersRoutes(core: CoreServices) {
    val members = core.repos.members
    val tenants = core.repos.tenants

    tenantRoutes(core) {
        adminOnly {
            // Everyone in the organisation, including those waiting to be let in, and those who have left only when asked
            get("/members") {
                val includeRemoved = call.request.queryParameters["includeRemoved"].toBoolean()
                call.respond(members.ofTenant(call.tenantContext.tenant.id, includeRemoved).map(MemberResponse::from))
            }

            // Adds someone by phone number who hasn't signed in, such as a person carried over from before. They belong to the organisation from the moment they
            // sign in and claim it.
            postJson<MemberRequest>("/members", addRules) { request ->
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val phone = MemberPhones.normalize(request.phone, context.tenant.defaultCountryCode) ?: throw Refusal(400, "phone-invalid", "That is not a phone number.", field = "phone")
                tenants.requireTeams(tenantId, listOfNotNull(request.teamId), "teamId")
                core.quotas.checkMember(tenantId)?.let { throw Refusal(403, it.code, it.reason) }

                val member =
                    Member(
                        id = UUID.randomUUID(),
                        tenantId = tenantId,
                        displayName = request.displayName.trim(),
                        phone = phone,
                        teamId = request.teamId,
                        role = request.role,
                        notificationScope = request.notificationScope,
                        status = MemberStatus.Unclaimed,
                        createdAt = core.clock.instant(),
                    )
                try {
                    core.db.transaction {
                        members.insert(member)
                        core.audit.write(tenantId, context.member.id, "member.added", "Added a person by their phone number.", "member", member.id)
                    }
                } catch (e: Exception) {
                    if (!e.isDuplicate()) throw e
                    throw phoneTaken()
                }

                call.respond(HttpStatusCode.Created, MemberResponse.from(member))
            }

            // Changes a member: who they are, their team, whether they are an admin, whose bookings they hear about, and whether they are let in or removed, which
            // is also how someone waiting for approval is approved or turned away. The organisation always keeps an admin: the change that would take the last one
            // is refused.
            putJson<MemberRequest>("/members/{id}", changeRules) { request ->
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val id = call.uuid("id")
                val phone =
                    if (request.phone.isNullOrBlank()) {
                        null
                    } else {
                        MemberPhones.normalize(request.phone, context.tenant.defaultCountryCode) ?: throw Refusal(400, "phone-invalid", "That is not a phone number.", field = "phone")
                    }
                tenants.requireTeams(tenantId, listOfNotNull(request.teamId), "teamId")

                val changed =
                    try {
                        core.db.transaction(retry = true) {
                            // The admins are locked before anything is decided from them, or two admins making each other members at the same moment would each see
                            // the other still there
                            val admins = members.lockActiveAdmins(tenantId)
                            // Whoever asks was an admin when the request was let in. One who has been removed since could otherwise let themselves back in
                            if (admins.none { it.id == context.member.id }) throw Refusal(403, "admin-only", "Only an admin can do this.")
                            val before = members.lock(tenantId, id) ?: return@transaction null

                            // Letting somebody back in is one more person, though they are on the list already
                            if (before.status == MemberStatus.Removed && request.membership == MembershipState.In) {
                                core.quotas.checkMember(tenantId)?.let { throw Refusal(403, it.code, it.reason) }
                            }

                            val status =
                                if (request.membership == MembershipState.Removed) {
                                    MemberStatus.Removed
                                } else if (before.accountId == null) {
                                    MemberStatus.Unclaimed
                                } else {
                                    MemberStatus.Active
                                }
                            if (status == MemberStatus.Unclaimed && phone == null) {
                                throw Refusal(400, "phone-needed", "Someone who hasn't signed in yet is found by their phone number, so it can't be left out.", field = "phone")
                            }

                            val staysAnAdmin = status == MemberStatus.Active && request.role == MemberRole.Admin
                            if (admins.any { it.id == id } && !staysAnAdmin && admins.size == 1) {
                                throw Refusal(409, "last-admin", "The organisation needs an admin, so the last one can't be made a member or removed.")
                            }

                            val after =
                                before.copy(
                                    displayName = request.displayName.trim(),
                                    phone = phone,
                                    teamId = request.teamId,
                                    role = request.role,
                                    notificationScope = request.notificationScope,
                                    status = status,
                                    updatedAt = core.clock.instant(),
                                )
                            members.save(after)
                            MemberAudit.describe(before, after)?.let { (action, summary) -> core.audit.write(tenantId, context.member.id, action, summary, "member", id) }
                            after
                        }
                    } catch (e: Exception) {
                        if (!e.isDuplicate()) throw e
                        throw phoneTaken()
                    }

                if (changed == null) call.respond(HttpStatusCode.NotFound) else call.respond(MemberResponse.from(changed))
            }
        }
    }

    orgInviteRoutes(core)
    inviteLinkRoutes(core)
    claimRoutes(core, core.claims)
}

private fun phoneTaken() = Refusal(409, "phone-taken", "Someone in this organisation has that number already.", field = "phone")
