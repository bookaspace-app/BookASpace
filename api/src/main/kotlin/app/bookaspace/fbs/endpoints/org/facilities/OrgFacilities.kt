@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.fbs.endpoints.org.facilities

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.legacy.Facilities
import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.data.entities.FacilityUnitAccess
import app.bookaspace.fbs.data.legacy.FacilityUnitAccesses
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.Validator
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.json.UuidSerializer
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class FacilityResponse(
    val id: UUID,
    val name: String,
    val group: String? = null,
    val availableToAll: Boolean,
    /** The units that can book it, when it isn't available to everyone. */
    val unitIds: List<UUID>,
) {
    companion object {
        fun from(facility: Facility, unitIds: Iterable<UUID>) =
            FacilityResponse(facility.id, facility.name, facility.group, facility.availableToAll, unitIds.sortedBy { it.toString().lowercase() })

        /**
         * Whether all of the units are the organisation's own. Anything else would be a facility open to a unit in
         * another organisation, which would then see it.
         */
        suspend fun allUnitsAreIn(db: Database, tenantId: UUID, unitIds: Collection<UUID>): Boolean {
            if (unitIds.isEmpty()) return true

            val ids = unitIds.toList()
            val known = db.count("SELECT COUNT(*) FROM Unit WHERE TenantId = ? AND Id IN (?)", tenantId, ids)
            return known == ids.size.toLong()
        }
    }
}

/** What is sent to make a facility. */
@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Facilities.Post.Request")
class FacilityPostRequest(
    var name: String = "",
    var group: String? = null,
    var availableToAll: Boolean = false,
    var unitIds: List<UUID> = emptyList(),
)

/** What is sent to change a facility. */
@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Facilities.ById.Put.Request")
class FacilityPutRequest(
    var name: String = "",
    var group: String? = null,
    var availableToAll: Boolean = false,
    var unitIds: List<UUID> = emptyList(),
    var id: UUID = UUID(0, 0),
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Facilities.ById.Delete.Request")
class FacilityDeleteRequest(var id: UUID = UUID(0, 0))

/** `FacilityBodyValidator`: the rules of what is sent to make or change a facility. */
private fun <R : Any> facilityBodyValidator(
    name: (R) -> String,
    group: (R) -> String?,
    availableToAll: (R) -> Boolean,
    unitIds: (R) -> List<UUID>,
): Validator<R> =
    validator {
        ruleFor("name", name) { must { it.trim().length in 1..100 }.withMessage("The name has to be between 1 and 100 characters.") }
        ruleFor("group", group) { must { it == null || it.trim().length <= 100 }.withMessage("The group can be up to 100 characters.") }
        ruleFor("unitIds", unitIds) {
            must { body, ids -> !availableToAll(body) || ids.isEmpty() }.withMessage("A facility that is available to everyone has no units to limit it to.")
        }
    }

private val postValidator = facilityBodyValidator<FacilityPostRequest>({ it.name }, { it.group }, { it.availableToAll }, { it.unitIds })
private val putValidator = facilityBodyValidator<FacilityPutRequest>({ it.name }, { it.group }, { it.availableToAll }, { it.unitIds })

/** `/t/{slug}/Facilities`, for the admins of the organisation to manage. (`Facilities/Bookable` is the OrgBookings slice's.) */
fun registerOrgFacilities(r: Routes) {
    r.tenant {
        admin {
            get("/Facilities") { listFacilities() }
            post<FacilityPostRequest>("/Facilities", postValidator) { createFacility() }
            put<FacilityPutRequest>("/Facilities/{id}", putValidator) { changeFacility() }
            delete<FacilityDeleteRequest>("/Facilities/{id}") { deleteFacility() }
        }
    }
}

/** Every facility of the organisation and who can book it, for its admins to manage. */
private suspend fun EndpointContext<NoRequest>.listFacilities() {
    val tenantId = tenant.id
    val facilities = core.db.select(Facilities, "WHERE TenantId = ? ORDER BY Name", tenantId)
    val access = core.db.select(FacilityUnitAccesses, "WHERE TenantId = ?", tenantId).groupBy({ it.facilityId }, { it.unitId })

    sendOk(facilities.map { FacilityResponse.from(it, access[it.id] ?: emptyList()) })
}

private suspend fun EndpointContext<FacilityPostRequest>.createFacility() {
    val tenantId = tenant.id
    val db = core.db
    core.quotas.checkFacility(tenantId)?.let { refusal ->
        addError(refusal.reason, refusal.code)
        return sendErrors(403)
    }

    val unitIds = req.unitIds.distinct()
    if (!FacilityResponse.allUnitsAreIn(db, tenantId, unitIds)) {
        addError(FacilityPostRequest::unitIds, "One of the units isn't one of this organisation's.", "unit-unknown")
        return sendErrors(400)
    }

    val facility =
        Facility(
            id = UUID.randomUUID(),
            tenantId = tenantId,
            name = req.name.trim(),
            group = if (req.group.isNullOrBlank()) null else req.group!!.trim(),
            availableToAll = req.availableToAll,
        )

    try {
        db.legacyTransaction {
            db.insert(Facilities, facility)
            if (unitIds.isNotEmpty()) {
                db.insertAll(FacilityUnitAccesses, unitIds.map { FacilityUnitAccess(id = UUID.randomUUID(), tenantId = tenantId, facilityId = facility.id, unitId = it) })
            }

            core.audit.write(tenantId, member.id, "facility.created", "Added the facility ${facility.name}.", "facility", facility.id)
        }
    } catch (e: Exception) {
        if (!e.isDuplicate()) throw e
        addError(FacilityPostRequest::name, "There is a facility with that name already.", "facility-exists")
        return sendErrors(409)
    }

    sendResponse(FacilityResponse.from(facility, unitIds), 201)
}

private enum class ChangeOutcome { NotFound, Changed }

/** Replaces what a facility is called, how it is grouped and who can book it. */
private suspend fun EndpointContext<FacilityPutRequest>.changeFacility() {
    val tenantId = tenant.id
    val db = core.db
    val id = req.id
    val unitIds = req.unitIds.distinct()
    val name = req.name.trim()
    val group = if (req.group.isNullOrBlank()) null else req.group!!.trim()
    val availableToAll = req.availableToAll

    if (!FacilityResponse.allUnitsAreIn(db, tenantId, unitIds)) {
        addError(FacilityPutRequest::unitIds, "One of the units isn't one of this organisation's.", "unit-unknown")
        return sendErrors(400)
    }

    var changed: Facility? = null
    try {
        val outcome =
            db.legacyTransaction {
                // Locked like it is when somebody books it, so a change and a booking are one after the other
                val facility =
                    db.selectOne(Facilities, "WHERE Id = ? AND TenantId = ? FOR UPDATE", id, tenantId) ?: return@legacyTransaction ChangeOutcome.NotFound

                db.execute("UPDATE Facility SET Name = ?, `Group` = ?, AvailableToAll = ? WHERE Id = ? AND TenantId = ?", name, group, availableToAll, id, tenantId)
                db.execute("DELETE FROM FacilityUnitAccess WHERE FacilityId = ? AND TenantId = ?", id, tenantId)
                if (unitIds.isNotEmpty()) {
                    db.insertAll(FacilityUnitAccesses, unitIds.map { FacilityUnitAccess(id = UUID.randomUUID(), tenantId = tenantId, facilityId = id, unitId = it) })
                }

                core.audit.write(
                    tenantId,
                    member.id,
                    "facility.changed",
                    if (facility.name == name) "Changed the facility $name." else "Changed the facility ${facility.name}, which is now $name.",
                    "facility",
                    id,
                )
                changed = facility.copy(name = name, group = group, availableToAll = availableToAll)
                ChangeOutcome.Changed
            }
        if (outcome == ChangeOutcome.NotFound) return sendNotFound()
    } catch (e: Exception) {
        if (!e.isDuplicate()) throw e
        addError(FacilityPutRequest::name, "There is a facility with that name already.", "facility-exists")
        return sendErrors(409)
    }

    sendOk(FacilityResponse.from(changed!!, unitIds))
}

private enum class DeleteOutcome { NotFound, InUse, Deleted }

/** Takes a facility away, unless anything was ever booked on it, as its bookings would have nothing to be for. */
private suspend fun EndpointContext<FacilityDeleteRequest>.deleteFacility() {
    val tenantId = tenant.id
    val db = core.db
    val id = req.id

    val outcome =
        db.legacyTransaction {
            // Locked the way bookings lock it, so that one made at the moment it is deleted is either seen here or finds it gone
            val facility =
                db.selectOne(Facilities, "WHERE Id = ? AND TenantId = ? FOR UPDATE", id, tenantId) ?: return@legacyTransaction DeleteOutcome.NotFound

            val booked = db.query("SELECT Id FROM Booking WHERE TenantId = ? AND FacilityId = ? LIMIT 1 FOR UPDATE", tenantId, id) { it.string(1) }.size
            if (booked > 0) return@legacyTransaction DeleteOutcome.InUse

            db.execute("DELETE FROM FacilityUnitAccess WHERE FacilityId = ? AND TenantId = ?", id, tenantId)
            db.execute("DELETE FROM Facility WHERE Id = ? AND TenantId = ?", id, tenantId)
            core.audit.write(tenantId, member.id, "facility.deleted", "Deleted the facility ${facility.name}.", "facility", id)
            DeleteOutcome.Deleted
        }

    when (outcome) {
        DeleteOutcome.NotFound -> sendNotFound()
        DeleteOutcome.InUse -> {
            addError("Something has been booked on it, so it can't be deleted.", "facility-in-use")
            sendErrors(409)
        }
        DeleteOutcome.Deleted -> sendNoContent()
    }
}
