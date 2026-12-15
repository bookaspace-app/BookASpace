package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
import java.util.UUID

data class Facility(
    val id: UUID,
    val tenantId: UUID,
    val name: String,
    /** What kind of facility it is, which facilities are grouped by when choosing one. */
    val group: String? = null,
    /** Whether every unit can book it. When false, only the units in [FacilityUnitAccess] can. */
    val availableToAll: Boolean = false,
)

/** Note that `Group` is a word SQL keeps: write it as `` `Group` `` or [group]`.sql` in a statement. */
object Facilities : Table<Facility>("Facility") {
    val id = uuid("Id", Facility::id).primaryKey()
    val tenantId = uuid("TenantId", Facility::tenantId)
    val name = string("Name", 100, Facility::name)
    val group = stringOrNull("Group", 100, Facility::group)
    val availableToAll = bool("AvailableToAll", Facility::availableToAll)

    init {
        uniqueIndex("UX_Facility_TenantId_Name", tenantId, name)
    }

    override fun read(row: Row) =
        Facility(id = row[id], tenantId = row[tenantId], name = row[name], group = row[group], availableToAll = row[availableToAll])
}
