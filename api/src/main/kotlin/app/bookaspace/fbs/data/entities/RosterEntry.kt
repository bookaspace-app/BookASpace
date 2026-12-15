package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
import java.util.UUID

/** Someone who can be named as a point of contact, whether or not they use the system. */
data class RosterEntry(
    val id: UUID,
    val tenantId: UUID,
    val name: String,
    val unit: String? = null,
    /** In E.164 form. */
    val phone: String,
)

object RosterEntries : Table<RosterEntry>("RosterEntry") {
    val id = uuid("Id", RosterEntry::id).primaryKey()
    val tenantId = uuid("TenantId", RosterEntry::tenantId)
    val name = string("Name", 200, RosterEntry::name)
    val unit = stringOrNull("Unit", 100, RosterEntry::unit)
    val phone = string("Phone", 32, RosterEntry::phone)

    init {
        uniqueIndex("UX_RosterEntry_TenantId_Phone", tenantId, phone)
    }

    override fun read(row: Row) =
        RosterEntry(id = row[id], tenantId = row[tenantId], name = row[name], unit = row[unit], phone = row[phone])
}
