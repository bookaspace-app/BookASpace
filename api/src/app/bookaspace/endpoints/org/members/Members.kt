@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.org.members

import app.bookaspace.http.Problems
import app.bookaspace.json.UuidSerializer
import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import io.ktor.openapi.JsonSchema
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** Whether somebody is in the organisation, which is all that is decided here about whether they can use it. */
@Serializable
@JsonSchema.Title("OrgMembersByIdPutMembershipState")
enum class MembershipState {
    /** In. They are active if they have signed in, and otherwise wait as unclaimed until they do. */
    In,

    Removed,
}

/**
 * What is sent to add or change a member. `phone`: with a plus, or 00, it is taken as it is, and without it is in the organisation's country. `membership` is
 * only read when changing one.
 */
@Serializable
class MemberRequest(
    val displayName: String = "",
    val phone: String? = null,
    val teamId: UUID? = null,
    val role: MemberRole = MemberRole.Member,
    val notificationScope: NotificationScope = NotificationScope.None,
    val membership: MembershipState = MembershipState.In,
)

internal fun Problems.nameRule(request: MemberRequest) =
    check(request.displayName.trim().length in 1..200, "displayName", "The name has to be between 1 and 200 characters.")

@Serializable
@JsonSchema.Title("OrgMembersMemberResponse")
class MemberResponse(
    val id: UUID,
    val displayName: String,
    /** In the form it is stored, such as +6591234567. */
    val phone: String?,
    val teamId: UUID?,
    val role: MemberRole,
    val notificationScope: NotificationScope,
    val status: MemberStatus,
    /** Whether they have signed in and been matched to an account. Members who haven't are added, or carried over, by phone number. */
    val hasAccount: Boolean,
) {
    companion object {
        fun from(member: Member) =
            MemberResponse(member.id, member.displayName, member.phone, member.teamId, member.role, member.notificationScope, member.status, member.accountId != null)
    }
}

/** What is written down of an admin changing somebody, in words with no name in them. */
object MemberAudit {
    /** What was done, or null if it changed nothing. The most important of what was done is the action. */
    fun describe(before: Member, after: Member): Pair<String, String>? {
        var action: String? = null
        val sentences = mutableListOf<String>()

        // Whether they are in, which is how somebody waiting is let in or turned away
        if (before.status == MemberStatus.Pending) {
            val (a, said) = if (after.status == MemberStatus.Removed) "member.turned_away" to "Turned a person away." else "member.let_in" to "Let a person in."
            action = a
            sentences += said
        } else if (before.status == MemberStatus.Removed && after.status != MemberStatus.Removed) {
            action = "member.let_back_in"
            sentences += "Let a person back in."
        } else if (before.status != MemberStatus.Removed && after.status == MemberStatus.Removed) {
            action = "member.removed"
            sentences += "Removed a person."
        }

        if (after.role != before.role) {
            action = action ?: if (after.role == MemberRole.Admin) "member.made_admin" else "member.made_member"
            sentences += if (after.role == MemberRole.Admin) "Made them an admin." else "Made them a member."
        }

        val details = mutableListOf<String>()
        if (after.displayName != before.displayName) details += "name"
        if (after.phone != before.phone) details += "phone number"
        if (after.teamId != before.teamId) details += "team"
        if (after.notificationScope != before.notificationScope) details += "whose bookings they are told about"

        if (details.isNotEmpty()) {
            action = action ?: "member.changed"
            sentences += "Changed their ${details.joinToString(", ")}."
        }

        return if (action == null) null else action to sentences.joinToString(" ")
    }
}
