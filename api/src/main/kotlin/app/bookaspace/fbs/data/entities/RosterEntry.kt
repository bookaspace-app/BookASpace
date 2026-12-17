package app.bookaspace.fbs.data.entities

import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

/** Someone who can be named as a point of contact, whether or not they use the system. */
data class RosterEntry(
    val id: UUID,
    val tenantId: UUID,
    val name: String,
    val unit: String? = null,
    /** In E.164 form. */
    val phone: String,
)

object RosterEntries : Table("RosterEntry") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val name = varchar("Name", 200)
    val unit = varchar("Unit", 100).nullable()
    val phone = varchar("Phone", 32)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_RosterEntry_TenantId_Phone", tenantId, phone)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: RosterEntry) {
        this[RosterEntries.id] = e.id
        this[RosterEntries.tenantId] = e.tenantId
        this[RosterEntries.name] = e.name
        this[RosterEntries.unit] = e.unit
        this[RosterEntries.phone] = e.phone
    }

    fun insert(e: RosterEntry) = insert { it.from(e) }
}

fun ResultRow.toRosterEntry() =
    RosterEntry(
        id = this[RosterEntries.id],
        tenantId = this[RosterEntries.tenantId],
        name = this[RosterEntries.name],
        unit = this[RosterEntries.unit],
        phone = this[RosterEntries.phone],
    )
