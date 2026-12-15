@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.fbs.entities

import app.bookaspace.fbs.json.OffsetDateTimeSerializer
import app.bookaspace.fbs.json.UuidSerializer
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/**
 * What the phone number sign-in's endpoints (`Auth`, `Booking`, `Facility`, `NominalRoll`, `Admin`) speak of: the shapes the API has always had, kept
 * as they are, and made from the tenant's rows by `Repository.Database`. They are what is in the JSON, so the order of the properties is the C#'s:
 * a derived class's before those of `Entity` (`row`, and `id`).
 */
interface Entity {
    /** Always 0 (it was the row of the spreadsheet these once were kept in), and written out in every one. */
    var row: Int

    /** What identifies it: the phone number for a [User], the name for a [Facility]. */
    val entityId: String?
}

@Serializable
class Booking(
    var startDateTime: OffsetDateTime? = null,
    var endDateTime: OffsetDateTime? = null,
    var conduct: String? = null,
    var description: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
    var facilityName: String? = null,
    var userPhone: String? = null,
    var id: UUID = UUID(0, 0),
    override var row: Int = 0,
) : Entity {
    override val entityId: String? get() = id.toString()

    /** A copy that can be changed without affecting this booking. */
    fun clone(): Booking =
        Booking(startDateTime, endDateTime, conduct, description, pocName, pocPhone, facilityName, userPhone, id, row)
}

@Serializable
class Facility(
    var name: String? = null,
    var group: String? = null,
    var scope: List<String>? = null,
    override var row: Int = 0,
) : Entity {
    override val entityId: String? get() = name

    /** Not in the JSON (a Kotlin property with no field is not written). */
    val availableForAll: Boolean get() = scope?.contains("All") ?: false
}

@Serializable
class NominalRoll(
    var name: String? = null,
    var unit: String? = null,
    var phone: String? = null,
    override var row: Int = 0,
) : Entity {
    override val entityId: String? get() = phone
}

@Serializable
class Otp(
    var phone: String? = null,
    var code: String? = null,
    var createdAt: OffsetDateTime? = null,
    override var row: Int = 0,
) : Entity {
    override val entityId: String? get() = phone
}

@Serializable
class User(
    var unit: String? = null,
    var name: String? = null,
    var phone: String? = null,
    var telegramChatId: String? = null,
    var notificationGroup: String? = null,
    var isAdmin: Boolean = false,
    override var row: Int = 0,
) : Entity {
    override val entityId: String? get() = phone

    /**
     * Whether this user can change or cancel bookings made by [bookedBy]:
     * their own bookings and those of anyone else in the same unit.
     */
    fun canManageBookingsOf(bookedBy: User?): Boolean =
        (phone != null && phone == bookedBy?.phone) || (unit != null && unit == bookedBy?.unit)
}
