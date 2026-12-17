package app.bookaspace.fbs.endpoints.org.units

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.OrgUnit
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Units
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.toOrgUnit
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.http.Refusal
import app.bookaspace.fbs.http.postJson
import app.bookaspace.fbs.http.putJson
import app.bookaspace.fbs.http.uuid
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.tenancy.adminOnly
import app.bookaspace.fbs.tenancy.tenantContext
import app.bookaspace.fbs.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import java.util.UUID
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * The endpoints of an organisation's units, `/t/{slug}/Units`: every member can list them (they are what people are asked to pick from), and admins add, rename and
 * delete them. This is the exemplar of a converted slice: ordinary Ktor routes, a request class in `Units.kt`, the validator on the route, Exposed for the data, a
 * [Refusal] for what is refused, and the organisation and the member from [tenantContext], which [tenantRoutes] found before the request was read.
 */
fun Route.unitsRoutes(core: CoreServices) {
    // A write that the unique index of unit names can refuse is a 409; anything else is not for this to handle
    suspend fun saveOrRefuse(write: suspend JdbcTransaction.() -> Unit) {
        try {
            core.db.transaction { write() }
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e
            throw Refusal(409, "unit-exists", "There is a unit with that name already.", field = "name")
        }
    }

    tenantRoutes(core) {
        get("/Units") {
            val tenantId = call.tenantContext.tenant.id
            val units = core.db.transaction { Units.selectAll().where { Units.tenantId eq tenantId }.orderBy(Units.name).map { it.toOrgUnit() } }
            call.respond(units.map(UnitResponse::from))
        }

        adminOnly {
            postJson<UnitRequest>("/Units", unitValidator) { request ->
                val context = call.tenantContext
                core.quotas.checkUnit(context.tenant.id)?.let { throw Refusal(403, it.code, it.reason) }

                val unit = OrgUnit(id = UUID.randomUUID(), tenantId = context.tenant.id, name = request.name.trim())
                saveOrRefuse { Units.insert(unit) }
                core.audit.write(unit.tenantId, context.member.id, "unit.created", "Added the unit ${unit.name}.", "unit", unit.id)
                call.respond(HttpStatusCode.Created, UnitResponse.from(unit))
            }

            putJson<UnitRequest>("/Units/{id}", unitValidator) { request ->
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val id = call.uuid("id")
                val name = request.name.trim()
                val unit = core.db.transaction { Units.selectAll().where { (Units.id eq id) and (Units.tenantId eq tenantId) }.firstOrNull()?.toOrgUnit() }
                    ?: return@putJson call.respond(HttpStatusCode.NotFound)

                saveOrRefuse { Units.update({ (Units.id eq id) and (Units.tenantId eq tenantId) }) { it[Units.name] = name } }
                if (unit.name != name) {
                    core.audit.write(tenantId, context.member.id, "unit.renamed", "Renamed the unit ${unit.name} to $name.", "unit", id)
                }

                call.respond(UnitResponse.from(unit.copy(name = name)))
            }

            delete("/Units/{id}") {
                val context = call.tenantContext
                val tenantId = context.tenant.id
                val id = call.uuid("id")

                // Takes a unit away, unless people are in it or bookings were made for it, as those would lose theirs. Members who have left don't count: they lose it,
                // and the facilities it could book are no longer available to it.
                val outcome =
                    core.db.transaction {
                        // A locking read, so that nobody moves into the unit between the count and the delete
                        val unit = Units.selectAll().where { (Units.id eq id) and (Units.tenantId eq tenantId) }.forUpdate().firstOrNull()?.toOrgUnit()
                            ?: return@transaction DeleteOutcome.NotFound
                        val members = TenantMembers.selectAll().where { (TenantMembers.tenantId eq tenantId) and (TenantMembers.unitId eq id) and (TenantMembers.status neq MemberStatus.Removed) }.count()
                        val bookings = Bookings.selectAll().where { (Bookings.tenantId eq tenantId) and (Bookings.unitId eq id) }.count()
                        if (members > 0 || bookings > 0) return@transaction DeleteOutcome.InUse

                        TenantMembers.update({ (TenantMembers.tenantId eq tenantId) and (TenantMembers.unitId eq id) }) { it[TenantMembers.unitId] = null }
                        FacilityUnitAccesses.deleteWhere { (FacilityUnitAccesses.tenantId eq tenantId) and (FacilityUnitAccesses.unitId eq id) }
                        Units.deleteWhere { (Units.id eq id) and (Units.tenantId eq tenantId) }
                        core.audit.write(tenantId, context.member.id, "unit.deleted", "Deleted the unit ${unit.name}.", "unit", id)
                        DeleteOutcome.Deleted
                    }

                when (outcome) {
                    DeleteOutcome.NotFound -> call.respond(HttpStatusCode.NotFound)
                    DeleteOutcome.InUse ->
                        throw Refusal(409, "unit-in-use", "Move the people in it to another unit first, and a unit that bookings were made for can't be deleted.")
                    DeleteOutcome.Deleted -> call.respond(HttpStatusCode.NoContent)
                }
            }
        }
    }
}

private enum class DeleteOutcome { NotFound, InUse, Deleted }

private val unitValidator =
    validator<UnitRequest> {
        ruleFor(UnitRequest::name) { must { it.trim().length in 1..100 }.withMessage("The name has to be between 1 and 100 characters.") }
    }

