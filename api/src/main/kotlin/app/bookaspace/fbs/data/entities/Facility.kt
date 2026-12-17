package app.bookaspace.fbs.data.entities

import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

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
object Facilities : Table("Facility") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val name = varchar("Name", 100)
    val group = varchar("Group", 100).nullable()
    val availableToAll = bool("AvailableToAll")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_Facility_TenantId_Name", tenantId, name)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: Facility) {
        this[Facilities.id] = e.id
        this[Facilities.tenantId] = e.tenantId
        this[Facilities.name] = e.name
        this[Facilities.group] = e.group
        this[Facilities.availableToAll] = e.availableToAll
    }

    fun insert(e: Facility) = insert { it.from(e) }
}

fun ResultRow.toFacility() =
    Facility(
        id = this[Facilities.id],
        tenantId = this[Facilities.tenantId],
        name = this[Facilities.name],
        group = this[Facilities.group],
        availableToAll = this[Facilities.availableToAll],
    )
