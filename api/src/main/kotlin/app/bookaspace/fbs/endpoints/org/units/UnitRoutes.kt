package app.bookaspace.fbs.endpoints.org.units

import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.OrgUnit
import app.bookaspace.fbs.data.legacy.Units
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator
import java.util.UUID

/**
 * The endpoints of an organisation's units, `/t/{slug}/Units`: every member can list them (they are what people are asked to pick from), and
 * admins add, rename and delete them. This is the exemplar of a slice: each endpoint is a function on its [EndpointContext] in this file, its
 * request class is in `Units.kt`, and the route table says who may call what.
 */
fun registerOrgUnits(r: Routes) {
    r.tenant {
        get("/Units") { listUnits() }
        admin {
            post<PostRequest>("/Units", nameValidator { it.name }) { createUnit() }
            put<PutRequest>("/Units/{id}", nameValidator { it.name }) { renameUnit() }
            delete<DeleteRequest>("/Units/{id}") { deleteUnit() }
        }
    }
}

private fun <R : Any> nameValidator(name: (R) -> String) =
    validator<R> {
        ruleFor("name", name) { must { it.trim().length in 1..100 }.withMessage("The name has to be between 1 and 100 characters.") }
    }

/** The units of the organisation, which every member can see, as they are what people are asked to pick from. */
private suspend fun EndpointContext<NoRequest>.listUnits() {
    val units = core.db.select(Units, "WHERE TenantId = ? ORDER BY Name", tenant.id)
    sendOk(units.map(UnitResponse::from))
}

private suspend fun EndpointContext<PostRequest>.createUnit() {
    core.quotas.checkUnit(tenant.id)?.let { refusal ->
        addError(refusal.reason, refusal.code)
        return sendErrors(403)
    }

    val unit = OrgUnit(id = UUID.randomUUID(), tenantId = tenant.id, name = req.name.trim())
    try {
        core.db.insert(Units, unit)
    } catch (e: Exception) {
        if (!e.isDuplicate()) throw e
        addError(PostRequest::name, "There is a unit with that name already.", "unit-exists")
        return sendErrors(409)
    }

    core.audit.write(unit.tenantId, member.id, "unit.created", "Added the unit ${unit.name}.", "unit", unit.id)
    sendResponse(UnitResponse.from(unit), 201)
}

private suspend fun EndpointContext<PutRequest>.renameUnit() {
    val tenantId = tenant.id
    val id = req.id
    val name = req.name.trim()
    val unit = core.db.selectOne(Units, "WHERE Id = ? AND TenantId = ?", id, tenantId) ?: return sendNotFound()

    try {
        core.db.execute("UPDATE Unit SET Name = ? WHERE Id = ? AND TenantId = ?", name, id, tenantId)
    } catch (e: Exception) {
        if (!e.isDuplicate()) throw e
        addError(PutRequest::name, "There is a unit with that name already.", "unit-exists")
        return sendErrors(409)
    }

    if (unit.name != name) {
        core.audit.write(tenantId, member.id, "unit.renamed", "Renamed the unit ${unit.name} to $name.", "unit", id)
    }

    sendOk(UnitResponse.from(unit.copy(name = name)))
}

private enum class DeleteOutcome { NotFound, InUse, Deleted }

/**
 * Takes a unit away, unless people are in it or bookings were made for it, as those would lose theirs. Members who
 * have left don't count: they lose it, and the facilities it could book are no longer available to it.
 */
private suspend fun EndpointContext<DeleteRequest>.deleteUnit() {
    val tenantId = tenant.id
    val id = req.id
    val db = core.db

    val outcome =
        db.legacyTransaction {
            // A locking read, so that nobody moves into the unit between the count and the delete
            val unit = db.queryOne("SELECT ${Units.columnList()} FROM Unit WHERE Id = ? AND TenantId = ? FOR UPDATE", id, tenantId) { Units.read(it) }
                ?: return@legacyTransaction DeleteOutcome.NotFound
            val members = db.count("SELECT COUNT(*) FROM TenantMember WHERE TenantId = ? AND UnitId = ? AND Status <> ?", tenantId, id, MemberStatus.Removed)
            val bookings = db.count("SELECT COUNT(*) FROM Booking WHERE TenantId = ? AND UnitId = ?", tenantId, id)
            if (members > 0 || bookings > 0) return@legacyTransaction DeleteOutcome.InUse

            db.execute("UPDATE TenantMember SET UnitId = NULL WHERE TenantId = ? AND UnitId = ?", tenantId, id)
            db.execute("DELETE FROM FacilityUnitAccess WHERE TenantId = ? AND UnitId = ?", tenantId, id)
            db.execute("DELETE FROM Unit WHERE Id = ? AND TenantId = ?", id, tenantId)
            core.audit.write(tenantId, member.id, "unit.deleted", "Deleted the unit ${unit.name}.", "unit", id)
            DeleteOutcome.Deleted
        }

    when (outcome) {
        DeleteOutcome.NotFound -> sendNotFound()
        DeleteOutcome.InUse -> {
            addError("Move the people in it to another unit first, and a unit that bookings were made for can't be deleted.", "unit-in-use")
            sendErrors(409)
        }
        DeleteOutcome.Deleted -> sendNoContent()
    }
}
