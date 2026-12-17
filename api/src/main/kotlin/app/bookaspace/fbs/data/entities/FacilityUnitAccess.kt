package app.bookaspace.fbs.data.entities

import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

/** A unit that can book a facility that isn't available to everyone. */
data class FacilityUnitAccess(
    val id: UUID,
    val tenantId: UUID,
    val facilityId: UUID,
    val unitId: UUID,
)

object FacilityUnitAccesses : Table("FacilityUnitAccess") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val facilityId = uuidText("FacilityId")
    val unitId = uuidText("UnitId")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_FacilityUnitAccess_FacilityId_UnitId", facilityId, unitId)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: FacilityUnitAccess) {
        this[FacilityUnitAccesses.id] = e.id
        this[FacilityUnitAccesses.tenantId] = e.tenantId
        this[FacilityUnitAccesses.facilityId] = e.facilityId
        this[FacilityUnitAccesses.unitId] = e.unitId
    }

    fun insert(e: FacilityUnitAccess) = insert { it.from(e) }
}

fun ResultRow.toFacilityUnitAccess() =
    FacilityUnitAccess(
        id = this[FacilityUnitAccesses.id],
        tenantId = this[FacilityUnitAccesses.tenantId],
        facilityId = this[FacilityUnitAccesses.facilityId],
        unitId = this[FacilityUnitAccesses.unitId],
    )
