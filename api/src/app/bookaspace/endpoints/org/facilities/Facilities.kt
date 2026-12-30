@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.org.facilities

import app.bookaspace.facilities.Facility
import app.bookaspace.http.Rules
import app.bookaspace.json.UuidSerializer
import io.ktor.openapi.JsonSchema
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("OrgFacilitiesFacilityResponse")
class FacilityResponse(
    val id: UUID,
    val name: String,
    val category: String? = null,
    val availableToAll: Boolean,
    /** The teams that can book it, when it isn't available to everyone. */
    val teamIds: List<UUID>,
) {
    companion object {
        fun from(facility: Facility) =
            FacilityResponse(facility.id, facility.name, facility.category, facility.isAvailableToAll, facility.teamIds.sortedBy { it.toString() })
    }
}

/** What is sent to make or change a facility. */
@Serializable
class FacilityRequest(
    val name: String = "",
    val category: String? = null,
    val availableToAll: Boolean = false,
    val teamIds: List<UUID> = emptyList(),
)

@Serializable
@JsonSchema.Title("OrgFacilitiesBookableGetResponse")
class BookableFacilityResponse(val id: UUID, val name: String, val category: String? = null)

internal val facilityRules: Rules<FacilityRequest> = {
    check(it.name.trim().length in 1..100, "name", "The name has to be between 1 and 100 characters.")
    check(it.category == null || it.category.trim().length <= 100, "category", "The category can be up to 100 characters.")
    check(!it.availableToAll || it.teamIds.isEmpty(), "teamIds", "A facility that is available to everyone has no teams to limit it to.")
}
