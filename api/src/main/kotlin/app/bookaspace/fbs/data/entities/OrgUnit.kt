package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
import java.util.UUID

/**
 * A part of a tenant that facilities can be limited to, and whose members can manage each
 * other's bookings.
 *
 * The C# class is `Unit`, and so is the table. It is `OrgUnit` here because a class called `Unit` would be taken for Kotlin's
 * own `Unit` wherever the two are in scope. The table is still `Unit`, and its object is [Units].
 */
data class OrgUnit(
    val id: UUID,
    val tenantId: UUID,
    val name: String,
)

object Units : Table<OrgUnit>("Unit") {
    val id = uuid("Id", OrgUnit::id).primaryKey()
    val tenantId = uuid("TenantId", OrgUnit::tenantId)
    val name = string("Name", 100, OrgUnit::name)

    init {
        uniqueIndex("UX_Unit_TenantId_Name", tenantId, name)
    }

    override fun read(row: Row) = OrgUnit(id = row[id], tenantId = row[tenantId], name = row[name])
}
