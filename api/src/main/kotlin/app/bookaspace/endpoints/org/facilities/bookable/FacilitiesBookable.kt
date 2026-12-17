@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.org.facilities.bookable

import app.bookaspace.bookings.BookingRules
import app.bookaspace.data.legacy.Facilities
import app.bookaspace.data.legacy.FacilityUnitAccesses
import app.bookaspace.http.EndpointContext
import app.bookaspace.http.NoRequest
import app.bookaspace.http.Routes
import app.bookaspace.json.UuidSerializer
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class BookableFacilityResponse(val id: UUID, val name: String, val group: String? = null)

/** `GET /t/{slug}/Facilities/Bookable` */
fun registerFacilitiesBookable(r: Routes) {
    r.tenant {
        get("/Facilities/Bookable") { listBookable() }
    }
}

/** The facilities the caller can book, which is what they are asked to pick from. */
private suspend fun EndpointContext<NoRequest>.listBookable() {
    val tenantId = tenant.id
    val member = member
    val facilities = core.db.select(Facilities, "WHERE TenantId = ? ORDER BY ${Facilities.group.sql}, Name", tenantId)
    val access = core.db.select(FacilityUnitAccesses, "WHERE TenantId = ?", tenantId).groupBy({ it.facilityId }, { it.unitId })

    sendOk(
        facilities
            .filter { BookingRules.canBook(member, it, access[it.id].orEmpty().toSet()) }
            .map { BookableFacilityResponse(it.id, it.name, it.group) },
    )
}
