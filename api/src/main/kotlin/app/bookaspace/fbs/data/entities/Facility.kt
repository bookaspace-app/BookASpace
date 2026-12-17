package app.bookaspace.fbs.data.entities

import java.util.UUID

data class Facility(
    val id: UUID,
    val tenantId: UUID,
    val name: String,
    /** What kind of facility it is, which facilities are grouped by when choosing one. */
    val group: String? = null,
    /** Whether every unit can book it. When false, only the units in [FacilityUnitAccess] can. */
    val availableToAll: Boolean = false,
)
