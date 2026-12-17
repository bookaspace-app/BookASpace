package app.bookaspace.fbs.data.entities

import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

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

object Units : Table("Unit") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val name = varchar("Name", 100)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_Unit_TenantId_Name", tenantId, name)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: OrgUnit) {
        this[Units.id] = e.id
        this[Units.tenantId] = e.tenantId
        this[Units.name] = e.name
    }

    fun insert(e: OrgUnit) = insert { it.from(e) }
}

fun ResultRow.toOrgUnit() =
    OrgUnit(
        id = this[Units.id],
        tenantId = this[Units.tenantId],
        name = this[Units.name],
    )
