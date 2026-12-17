@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.org.facilities

import app.bookaspace.app.CoreServices
import app.bookaspace.data.isDuplicate
import app.bookaspace.facilities.Facility
import app.bookaspace.http.Refusal
import app.bookaspace.http.postJson
import app.bookaspace.http.putJson
import app.bookaspace.http.uuid
import app.bookaspace.http.validator
import app.bookaspace.json.UuidSerializer
import app.bookaspace.tenancy.adminOnly
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class FacilityResponse(
    val id: UUID,
    val name: String,
    val category: String? = null,
    val availableToAll: Boolean,
    /** The teams that can book it, when it isn't available to everyone. */
    val teamIds: List<UUID>,
) {
    companion object {
        fun from(facility: Facility) =
            FacilityResponse(facility.id, facility.name, facility.category, facility.isAvailableToAll, facility.teamIds.sortedBy { it.toString().lowercase() })
    }
}

/** What is sent to make a facility, and to change one. */
@Serializable
class FacilityBody(
    val name: String = "",
    val category: String? = null,
    val availableToAll: Boolean = false,
    val teamIds: List<UUID> = emptyList(),
)

private val facilityValidator =
    validator<FacilityBody> {
        ruleFor(FacilityBody::name) { must { it.trim().length in 1..100 }.withMessage("The name has to be between 1 and 100 characters.") }
        ruleFor(FacilityBody::category) { must { it == null || it.trim().length <= 100 }.withMessage("The category can be up to 100 characters.") }
        ruleFor(FacilityBody::teamIds) {
            must { body, ids -> !body.availableToAll || ids.isEmpty() }.withMessage("A facility that is available to everyone has no teams to limit it to.")
        }
    }

/** `/t/{slug}/Facilities`, for the admins of the organisation to manage. (`Facilities/Bookable` is the OrgBookings slice's.) */
fun Route.orgFacilitiesRoutes(core: CoreServices) {
    val repos = core.repos

    // A team of another organisation would let that organisation's people see this one's facility
    suspend fun requireOwnTeams(tenantId: UUID, teamIds: Collection<UUID>) {
        if (teamIds.isNotEmpty() && !repos.tenants.teams(tenantId).map { it.id }.containsAll(teamIds)) {
            throw Refusal(400, "team-unknown", "One of the teams isn't one of this organisation's.", field = "teamIds")
        }
    }

    suspend fun <T> saveOrRefuse(write: suspend () -> T): T {
        try {
            return write()
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e
            throw Refusal(409, "facility-exists", "There is a facility with that name already.", field = "name")
        }
    }

    tenantRoutes(core) {
        adminOnly {
            get("/Facilities") { call.respond(repos.facilities.ofTenant(call.tenantContext.tenant.id).map(FacilityResponse::from)) }

            postJson<FacilityBody>("/Facilities", facilityValidator) { request ->
                val context = call.tenantContext
                val tenantId = context.tenant.id
                core.quotas.checkFacility(tenantId)?.let { throw Refusal(403, it.code, it.reason) }

                val teamIds = request.teamIds.distinct()
                requireOwnTeams(tenantId, teamIds)

                val facility =
                    Facility(
                        id = UUID.randomUUID(),
                        tenantId = tenantId,
                        name = request.name.trim(),
                        category = request.category?.trim()?.ifEmpty { null },
                        isAvailableToAll = request.availableToAll,
                        teamIds = teamIds.toSet(),
                        createdAt = core.clock.instant(),
                    )
                saveOrRefuse {
                    core.db.transaction {
                        repos.facilities.insert(facility)
                        core.audit.write(tenantId, context.member.id, "facility.created", "Added the facility ${facility.name}.", "facility", facility.id)
                    }
                }

                call.respond(HttpStatusCode.Created, FacilityResponse.from(facility))
            }

            putJson<FacilityBody>("/Facilities/{id}", facilityValidator) { request ->
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val id = call.uuid("id")
                val teamIds = request.teamIds.distinct()
                requireOwnTeams(tenantId, teamIds)

                val changed =
                    saveOrRefuse {
                        core.db.transaction {
                            // Locked like it is when somebody books it, so a change and a booking are one after the other
                            val facility = repos.facilities.lock(tenantId, listOf(id)).singleOrNull() ?: return@transaction null
                            val name = request.name.trim()
                            val after =
                                facility.copy(
                                    name = name,
                                    category = request.category?.trim()?.ifEmpty { null },
                                    isAvailableToAll = request.availableToAll,
                                    teamIds = teamIds.toSet(),
                                    updatedAt = core.clock.instant(),
                                )
                            repos.facilities.save(after)
                            val summary = if (facility.name == name) "Changed the facility $name." else "Changed the facility ${facility.name}, which is now $name."
                            core.audit.write(tenantId, context.member.id, "facility.changed", summary, "facility", id)
                            after
                        }
                    }

                if (changed == null) call.respond(HttpStatusCode.NotFound) else call.respond(FacilityResponse.from(changed))
            }

            delete("/Facilities/{id}") {
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val id = call.uuid("id")

                // Takes a facility away, unless anything was ever booked on it, as its bookings would have nothing to be for
                val outcome =
                    core.db.transaction {
                        // Locked the way bookings lock it, so that one made at the moment it is deleted is either seen here or finds it gone
                        val facility = repos.facilities.lock(tenantId, listOf(id)).singleOrNull() ?: return@transaction DeleteOutcome.NotFound
                        if (repos.bookings.existsForFacility(tenantId, id)) return@transaction DeleteOutcome.InUse

                        repos.facilities.delete(tenantId, id)
                        core.audit.write(tenantId, context.member.id, "facility.deleted", "Deleted the facility ${facility.name}.", "facility", id)
                        DeleteOutcome.Deleted
                    }

                when (outcome) {
                    DeleteOutcome.NotFound -> call.respond(HttpStatusCode.NotFound)
                    DeleteOutcome.InUse -> throw Refusal(409, "facility-in-use", "Something has been booked on it, so it can't be deleted.")
                    DeleteOutcome.Deleted -> call.respond(HttpStatusCode.NoContent)
                }
            }
        }
    }
}

private enum class DeleteOutcome { NotFound, InUse, Deleted }
