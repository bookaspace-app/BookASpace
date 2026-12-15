@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.fbs.endpoints.org.units

import app.bookaspace.fbs.data.entities.OrgUnit
import app.bookaspace.fbs.json.UuidSerializer
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class UnitResponse(val id: UUID, val name: String) {
    companion object {
        fun from(unit: OrgUnit) = UnitResponse(unit.id, unit.name)
    }
}

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Units.Post.Request")
class PostRequest(var name: String = "")

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Units.ById.Put.Request")
class PutRequest(var id: UUID = UUID(0, 0), var name: String = "")

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Units.ById.Delete.Request")
class DeleteRequest(var id: UUID = UUID(0, 0))
