@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.fbs.endpoints.org.members

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.http.Validator
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.json.UuidSerializer
import java.util.UUID
import kotlin.reflect.KProperty1
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/**
 * What is sent to add or change a member. (`MemberBody`: the request classes of the two endpoints have these properties.)
 *
 * `phone`: with a plus, or 00, it is taken as it is, and without it is in the organisation's country.
 */
@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Members.Post.Request")
class PostRequest(
    var displayName: String = "",
    var phone: String? = null,
    var unitId: UUID? = null,
    var role: MemberRole = MemberRole.Member,
    var notificationScope: NotificationScope = NotificationScope.None,
)

/** Whether somebody is in the organisation, which is all that is decided here about whether they can use it. */
@Serializable
enum class MembershipState {
    /** In. They are active if they have signed in, and otherwise wait as unclaimed until they do. */
    In,

    Removed,
}

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Members.ById.Put.Request")
class PutRequest(
    var id: UUID = UUID(0, 0),
    var displayName: String = "",
    var phone: String? = null,
    var unitId: UUID? = null,
    var role: MemberRole = MemberRole.Member,
    var notificationScope: NotificationScope = NotificationScope.None,
    var membership: MembershipState = MembershipState.In,
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Members.Get.Request")
class GetRequest(
    /** Also the people who have left, who are left out unless this is set. */
    var includeRemoved: Boolean = false,
)

/** The rules of `MemberBodyValidator<T>`, for a request that has the properties of a `MemberBody`, followed by what [more] adds. */
internal fun <R : Any> memberBodyValidator(
    displayName: KProperty1<R, String>,
    role: KProperty1<R, MemberRole>,
    notificationScope: KProperty1<R, NotificationScope>,
    more: app.bookaspace.fbs.http.ValidatorBuilder<R>.() -> Unit,
): Validator<R> =
    validator {
        ruleFor(displayName) { must { it.trim().length in 1..200 }.withMessage("The name has to be between 1 and 200 characters.") }
        ruleFor(role) { isInEnum() }
        ruleFor(notificationScope) { isInEnum() }
        more()
    }

@Serializable
class MemberResponse(
    val id: UUID,
    val displayName: String,
    /** In the form it is stored, such as +6591234567. */
    val phone: String?,
    val unitId: UUID?,
    val role: MemberRole,
    val notificationScope: NotificationScope,
    val status: MemberStatus,
    /** Whether they have signed in and been matched to an account. Members who haven't are added, or carried over, by phone number. */
    val hasAccount: Boolean,
) {
    companion object {
        fun from(member: TenantMember) =
            MemberResponse(member.id, member.displayName, member.phone, member.unitId, member.role, member.notificationScope, member.status, member.userId != null)
    }
}

object MemberChecks {
    /** Whether the unit is one of the organisation's, or there is none. */
    suspend fun unitIsIn(db: Database, tenantId: UUID, unitId: UUID?): Boolean {
        if (unitId == null) return true
        return db.exists("SELECT 1 FROM Unit WHERE Id = ? AND TenantId = ?", unitId, tenantId)
    }

    /** How many active admins there are, read so that no other change can be made to them until the transaction ends. */
    suspend fun lockActiveAdmins(db: Database, tenantId: UUID): List<TenantMember> =
        db.select(TenantMembers, "WHERE TenantId = ? AND Role = ? AND Status = ? FOR UPDATE", tenantId, MemberRole.Admin, MemberStatus.Active)
}

/** What is written down of an admin changing somebody, in words with no name in them. */
object MemberAudit {
    /** What was done, or null if it changed nothing. The most important of what was done is the action. */
    fun describe(
        before: TenantMember,
        status: MemberStatus,
        displayName: String,
        phone: String?,
        unitId: UUID?,
        role: MemberRole,
        scope: NotificationScope,
    ): Pair<String, String>? {
        var action: String? = null
        val sentences = mutableListOf<String>()

        // Whether they are in, which is how somebody waiting is let in or turned away
        if (before.status == MemberStatus.Pending) {
            val (a, said) = if (status == MemberStatus.Removed) "member.turned_away" to "Turned a person away." else "member.let_in" to "Let a person in."
            action = a
            sentences += said
        } else if (before.status == MemberStatus.Removed && status != MemberStatus.Removed) {
            action = "member.let_back_in"
            sentences += "Let a person back in."
        } else if (before.status != MemberStatus.Removed && status == MemberStatus.Removed) {
            action = "member.removed"
            sentences += "Removed a person."
        }

        if (role != before.role) {
            action = action ?: if (role == MemberRole.Admin) "member.made_admin" else "member.made_member"
            sentences += if (role == MemberRole.Admin) "Made them an admin." else "Made them a member."
        }

        val details = mutableListOf<String>()
        if (displayName != before.displayName) details += "name"
        if (phone != before.phone) details += "phone number"
        if (unitId != before.unitId) details += "unit"
        if (scope != before.notificationScope) details += "whose bookings they are told about"

        if (details.isNotEmpty()) {
            action = action ?: "member.changed"
            sentences += "Changed their ${details.joinToString(", ")}."
        }

        return if (action == null) null else action to sentences.joinToString(" ")
    }
}
