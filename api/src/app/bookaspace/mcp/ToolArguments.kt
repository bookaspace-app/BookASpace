@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.mcp

import app.bookaspace.bookings.MAX_SLOTS
import app.bookaspace.endpoints.org.bookings.BookingResponse
import app.bookaspace.endpoints.org.facilities.BookableFacilityResponse
import app.bookaspace.json.OffsetDateTimeSerializer
import app.bookaspace.json.UuidSerializer
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import io.ktor.openapi.JsonSchema.Description
import io.ktor.openapi.JsonSchema.MaxItems
import io.ktor.openapi.JsonSchema.MinItems
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.OffsetDateTime
import java.util.UUID

/*
 * What the tools take and give. The schema an assistant is shown is made from these classes (see [toolSchema]): a property without a default is required, and its
 * description is what the assistant is told about it.
 */

private const val ORGANIZATION = "The slug of the organization, from list_organizations"
private const val BOOKING_ID = "The ID of the booking"

@Serializable
internal class NoArguments

/** What is asked of one organisation, which is every tool but the one that lists them. */
internal interface InOrganization {
    val organization: String
}

@Serializable
internal class OrganizationArguments(@Description(ORGANIZATION) override val organization: String) : InOrganization

@Serializable
internal class ListBookingsArguments(
    @Description(ORGANIZATION) override val organization: String,
    @Description("The start of the window") val from: OffsetDateTime? = null,
    @Description("The end of the window") val to: OffsetDateTime? = null,
    @Description("Only bookings of this facility") val facilityId: UUID? = null,
    @Description("Only bookings the person made") val mine: Boolean = false,
) : InOrganization

@Serializable
internal class BookingArguments(
    @Description(ORGANIZATION) override val organization: String,
    @Description(BOOKING_ID) val bookingId: UUID,
) : InOrganization

@Serializable
internal class CreateBookingsArguments(
    @Description(ORGANIZATION) override val organization: String,
    @Description("What the booking is for, up to 100 characters") val title: String,
    @Description("More about it, up to 2000 characters") val description: String? = null,
    @Description("Who to contact about it") val contactName: String? = null,
    @Description("The phone number of the contact") val contactPhone: String? = null,
    @Description("What to book, and when") @MinItems(1) @MaxItems(MAX_SLOTS) val slots: List<SlotArguments>,
) : InOrganization

/** The API's own `Slot` has defaults, so that what is missing is found by its rules. Here that would tell an assistant that it can leave them out. */
@Serializable
@SerialName("Slot")
internal class SlotArguments(
    @Description("The ID of the facility, from list_facilities") val facilityId: UUID,
    @Description("When it starts, in the future") val startDateTime: OffsetDateTime,
    @Description("When it ends") val endDateTime: OffsetDateTime,
)

@Serializable
internal class UpdateBookingArguments(
    @Description(ORGANIZATION) override val organization: String,
    @Description(BOOKING_ID) val bookingId: UUID,
    @Description("The new title") val title: String? = null,
    @Description("The new description") val description: String? = null,
    @Description("The new contact") val contactName: String? = null,
    @Description("The new phone number of the contact") val contactPhone: String? = null,
    @Description("The new start") val startDateTime: OffsetDateTime? = null,
    @Description("The new end") val endDateTime: OffsetDateTime? = null,
) : InOrganization

// What they give. A tool's result has to be an object, so a list is in one

@Serializable
internal class Organizations(val organizations: List<Organization>)

@Serializable
internal class Organization(
    val slug: String,
    val name: String,
    val timeZone: String,
    val slotMinutes: Int,
    val role: MemberRole,
    /** Whether they are in, or still wait to be let in. */
    val membership: MemberStatus,
    val canUse: Boolean,
)

@Serializable
internal class Facilities(val facilities: List<BookableFacilityResponse>)

@Serializable
internal class Bookings(val bookings: List<BookingResponse>, val more: Boolean = false)

@Serializable
internal class Cancelled(val cancelledBookingId: UUID)
