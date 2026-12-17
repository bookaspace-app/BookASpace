@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.org.facilities

import app.bookaspace.facilities.Facility
import app.bookaspace.http.validator
import app.bookaspace.json.UuidSerializer
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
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
class BookableFacilityResponse(val id: UUID, val name: String, val category: String? = null)

internal val facilityValidator =
    validator<FacilityRequest> {
        ruleFor(FacilityRequest::name) { must { it.trim().length in 1..100 }.withMessage("The name has to be between 1 and 100 characters.") }
        ruleFor(FacilityRequest::category) { must { it == null || it.trim().length <= 100 }.withMessage("The category can be up to 100 characters.") }
        ruleFor(FacilityRequest::teamIds) {
            must { request, ids -> !request.availableToAll || ids.isEmpty() }.withMessage("A facility that is available to everyone has no teams to limit it to.")
        }
    }
