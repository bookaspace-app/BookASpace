@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.fbs.endpoints.org.units

import app.bookaspace.fbs.data.entities.OrgUnit
import app.bookaspace.fbs.json.UuidSerializer
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class UnitResponse(val id: UUID, val name: String) {
    companion object {
        fun from(unit: OrgUnit) = UnitResponse(unit.id, unit.name)
    }
}

/** The body of adding a unit and of renaming one. */
@Serializable
class UnitRequest(val name: String = "")
