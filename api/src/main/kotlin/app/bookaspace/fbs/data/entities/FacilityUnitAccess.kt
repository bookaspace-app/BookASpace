package app.bookaspace.fbs.data.entities

import java.util.UUID

/** A unit that can book a facility that isn't available to everyone. */
data class FacilityUnitAccess(
    val id: UUID,
    val tenantId: UUID,
    val facilityId: UUID,
    val unitId: UUID,
)
