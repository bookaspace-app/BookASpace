@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.org.facilities.bookable

import app.bookaspace.app.CoreServices
import app.bookaspace.bookings.BookingRules
import app.bookaspace.json.UuidSerializer
import app.bookaspace.tenancy.tenantContext
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class BookableFacilityResponse(val id: UUID, val name: String, val group: String? = null)

/** `GET /t/{slug}/Facilities/Bookable`: the facilities the caller can book, which is what they are asked to pick from. In [app.bookaspace.tenancy.tenantRoutes]. */
fun Route.bookableFacilitiesRoute(core: CoreServices) {
    get("/Facilities/Bookable") {
        val context = call.tenantContext
        val bookable =
            core.repos.facilities.ofTenant(context.tenant.id)
                .filter { BookingRules.canBook(context.member, it) }
                .sortedWith(compareBy<app.bookaspace.facilities.Facility, String?>(nullsFirst(String.CASE_INSENSITIVE_ORDER)) { it.category }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        call.respond(bookable.map { BookableFacilityResponse(it.id, it.name, it.category) })
    }
}
