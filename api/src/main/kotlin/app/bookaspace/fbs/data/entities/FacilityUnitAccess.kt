package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
import java.util.UUID

/** A unit that can book a facility that isn't available to everyone. */
data class FacilityUnitAccess(
    val id: UUID,
    val tenantId: UUID,
    val facilityId: UUID,
    val unitId: UUID,
)

object FacilityUnitAccesses : Table<FacilityUnitAccess>("FacilityUnitAccess") {
    val id = uuid("Id", FacilityUnitAccess::id).primaryKey()
    val tenantId = uuid("TenantId", FacilityUnitAccess::tenantId)
    val facilityId = uuid("FacilityId", FacilityUnitAccess::facilityId)
    val unitId = uuid("UnitId", FacilityUnitAccess::unitId)

    init {
        uniqueIndex("UX_FacilityUnitAccess_FacilityId_UnitId", facilityId, unitId)
    }

    override fun read(row: Row) =
        FacilityUnitAccess(id = row[id], tenantId = row[tenantId], facilityId = row[facilityId], unitId = row[unitId])
}
