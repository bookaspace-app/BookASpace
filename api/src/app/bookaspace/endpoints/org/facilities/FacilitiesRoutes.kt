package app.bookaspace.endpoints.org.facilities

import app.bookaspace.app.CoreServices
import app.bookaspace.data.isDuplicate
import app.bookaspace.endpoints.org.teams.requireTeams
import app.bookaspace.facilities.Facility
import app.bookaspace.http.Refusal
import app.bookaspace.http.postJson
import app.bookaspace.http.putJson
import app.bookaspace.http.uuid
import app.bookaspace.openapi.responds
import app.bookaspace.tenancy.adminOnly
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import java.util.UUID

/**
 * The facilities of an organisation, `/t/{slug}/facilities`: its admins manage them, and any member can list the ones they can book (`/facilities/bookable`),
 * which is what they are asked to pick from.
 */
fun Route.facilitiesRoutes(core: CoreServices) {
    val facilities = core.repos.facilities

    fun exists() = Refusal(409, "facility-exists", "There is a facility with that name already.", field = "name")

    tenantRoutes(core) {
        get("/facilities/bookable") {
            val context = call.tenantContext
            call.respond(
                facilities.ofTenant(context.tenant.id)
                    .filter { context.isAdmin || it.isBookableBy(context.member.teamId) }
                    .sortedWith(compareBy<Facility, String>(String.CASE_INSENSITIVE_ORDER) { it.category.orEmpty() }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                    .map { BookableFacilityResponse(it.id, it.name, it.category) },
            )
        }

        adminOnly {
            get("/facilities") {
                call.respond(facilities.ofTenant(call.tenantContext.tenant.id).map(FacilityResponse::from))
            }

            postJson<FacilityRequest>("/facilities", facilityRules) { request ->
                val context = call.tenantContext
                val tenantId = context.tenant.id
                core.quotas.checkFacility(tenantId)?.let { throw Refusal(403, it.code, it.reason) }

                val teamIds = request.teamIds.toSet()
                core.repos.tenants.requireTeams(tenantId, teamIds, "teamIds")

                val facility =
                    Facility(
                        id = UUID.randomUUID(),
                        tenantId = tenantId,
                        name = request.name.trim(),
                        category = request.category?.trim()?.ifEmpty { null },
                        isAvailableToAll = request.availableToAll,
                        teamIds = teamIds,
                        createdAt = core.clock.instant(),
                    )
                try {
                    core.db.transaction {
                        facilities.insert(facility)
                        core.audit.write(tenantId, context.member.id, "facility.created", "Added the facility ${facility.name}.", "facility", facility.id)
                    }
                } catch (e: Exception) {
                    if (!e.isDuplicate()) throw e
                    throw exists()
                }

                call.respond(HttpStatusCode.Created, FacilityResponse.from(facility))
            }.responds<FacilityResponse>(HttpStatusCode.Created)

            // Replaces what a facility is called, how it is grouped and who can book it
            putJson<FacilityRequest>("/facilities/{id}", facilityRules) { request ->
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val id = call.uuid("id")
                val teamIds = request.teamIds.toSet()
                core.repos.tenants.requireTeams(tenantId, teamIds, "teamIds")

                val changed =
                    try {
                        core.db.transaction {
                            // Locked like it is when somebody books it, so a change and a booking are one after the other
                            val before = facilities.lock(tenantId, listOf(id)).singleOrNull() ?: return@transaction null

                            val after =
                                before.copy(
                                    name = request.name.trim(),
                                    category = request.category?.trim()?.ifEmpty { null },
                                    isAvailableToAll = request.availableToAll,
                                    teamIds = teamIds,
                                    updatedAt = core.clock.instant(),
                                )
                            facilities.save(after)
                            core.audit.write(
                                tenantId,
                                context.member.id,
                                "facility.changed",
                                if (before.name == after.name) "Changed the facility ${after.name}." else "Changed the facility ${before.name}, which is now ${after.name}.",
                                "facility",
                                id,
                            )
                            after
                        }
                    } catch (e: Exception) {
                        if (!e.isDuplicate()) throw e
                        throw exists()
                    }

                if (changed == null) call.respond(HttpStatusCode.NotFound) else call.respond(FacilityResponse.from(changed))
            }.responds<FacilityResponse>()

            // Takes a facility away, unless anything was ever booked on it, as its bookings would have nothing to be for
            delete("/facilities/{id}") {
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val id = call.uuid("id")

                val deleted =
                    core.db.transaction {
                        // Locked the way bookings lock it, so that one made at the moment it is deleted is either seen here or finds it gone
                        val facility = facilities.lock(tenantId, listOf(id)).singleOrNull() ?: return@transaction null
                        if (core.repos.bookings.existsForFacility(tenantId, id)) throw Refusal(409, "facility-in-use", "Something has been booked on it, so it can't be deleted.")

                        facilities.delete(tenantId, id)
                        core.audit.write(tenantId, context.member.id, "facility.deleted", "Deleted the facility ${facility.name}.", "facility", id)
                    }

                if (deleted == null) call.respond(HttpStatusCode.NotFound) else call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
