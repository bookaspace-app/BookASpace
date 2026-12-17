package app.bookaspace.fbs.endpoints.org.teams

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.http.Refusal
import app.bookaspace.fbs.http.postJson
import app.bookaspace.fbs.http.putJson
import app.bookaspace.fbs.http.uuid
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.tenancy.adminOnly
import app.bookaspace.fbs.tenancy.tenantContext
import app.bookaspace.fbs.tenancy.tenantRoutes
import app.bookaspace.fbs.tenants.Team
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import java.util.UUID

/**
 * The endpoints of an organisation's teams, `/t/{slug}/Teams`: every member can list them (they are what people are asked to pick from), and admins add, rename and
 * delete them. This is the exemplar of a converted slice: ordinary Ktor routes, a request class in `Teams.kt`, the validator on the route, repositories for the data, a
 * [Refusal] for what is refused, and the organisation and the member from [tenantContext], which [tenantRoutes] found before the request was read.
 */
fun Route.teamsRoutes(core: CoreServices) {
    val tenants = core.repos.tenants

    // A write that the unique index of team names can refuse is a 409; anything else is not for this to handle
    suspend fun saveOrRefuse(write: suspend () -> Unit) {
        try {
            write()
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e
            throw Refusal(409, "team-exists", "There is a team with that name already.", field = "name")
        }
    }

    tenantRoutes(core) {
        get("/Teams") {
            call.respond(tenants.teams(call.tenantContext.tenant.id).map(TeamResponse::from))
        }

        adminOnly {
            postJson<TeamRequest>("/Teams", teamValidator) { request ->
                val context = call.tenantContext
                core.quotas.checkTeam(context.tenant.id)?.let { throw Refusal(403, it.code, it.reason) }

                val team = Team(id = UUID.randomUUID(), tenantId = context.tenant.id, name = request.name.trim(), createdAt = core.clock.instant())
                saveOrRefuse { tenants.insertTeam(team) }
                core.audit.write(team.tenantId, context.member.id, "team.created", "Added the team ${team.name}.", "team", team.id)
                call.respond(HttpStatusCode.Created, TeamResponse.from(team))
            }

            putJson<TeamRequest>("/Teams/{id}", teamValidator) { request ->
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val id = call.uuid("id")
                val name = request.name.trim()
                val team = tenants.findTeam(tenantId, id) ?: return@putJson call.respond(HttpStatusCode.NotFound)

                saveOrRefuse { tenants.renameTeam(tenantId, id, name) }
                if (team.name != name) {
                    core.audit.write(tenantId, context.member.id, "team.renamed", "Renamed the team ${team.name} to $name.", "team", id)
                }

                call.respond(TeamResponse.from(team.copy(name = name)))
            }

            delete("/Teams/{id}") {
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val id = call.uuid("id")

                // Takes a team away, unless people are in it or bookings were made for it, as those would lose theirs. Members who have left don't count: they lose it,
                // and the facilities it could book are no longer available to it.
                val outcome =
                    core.db.transaction {
                        // A locking read, so that nobody moves into the team between the count and the delete
                        val team = tenants.lockTeam(tenantId, id) ?: return@transaction DeleteOutcome.NotFound
                        if (core.repos.members.countInTeam(tenantId, id) > 0 || core.repos.bookings.countForTeam(tenantId, id) > 0) return@transaction DeleteOutcome.InUse

                        tenants.deleteTeam(tenantId, id)
                        core.audit.write(tenantId, context.member.id, "team.deleted", "Deleted the team ${team.name}.", "team", id)
                        DeleteOutcome.Deleted
                    }

                when (outcome) {
                    DeleteOutcome.NotFound -> call.respond(HttpStatusCode.NotFound)
                    DeleteOutcome.InUse ->
                        throw Refusal(409, "team-in-use", "Move the people in it to another team first, and a team that bookings were made for can't be deleted.")
                    DeleteOutcome.Deleted -> call.respond(HttpStatusCode.NoContent)
                }
            }
        }
    }
}

private enum class DeleteOutcome { NotFound, InUse, Deleted }

private val teamValidator =
    validator<TeamRequest> {
        ruleFor(TeamRequest::name) { must { it.trim().length in 1..100 }.withMessage("The name has to be between 1 and 100 characters.") }
    }
