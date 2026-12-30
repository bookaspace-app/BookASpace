@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.endpoints.org.invites

import app.bookaspace.json.InstantSerializer
import app.bookaspace.json.UuidSerializer
import app.bookaspace.members.Invite
import app.bookaspace.members.MemberRole
import io.ktor.openapi.JsonSchema
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("OrgInvitesInviteStatus")
enum class InviteStatus {
    Active,
    Expired,
    Revoked,
    UsedUp,
}

@Serializable
@JsonSchema.Title("OrgInvitesInviteResponse")
class InviteResponse(
    val id: UUID,
    val role: MemberRole,
    val teamId: UUID?,
    val expiresAt: Instant,
    val maxUses: Int,
    val uses: Int,
    val status: InviteStatus,
    val createdAt: Instant,
) {
    companion object {
        fun from(invite: Invite, now: Instant) =
            InviteResponse(invite.id, invite.role, invite.teamId, invite.expiresAt, invite.maxUses, invite.uses, statusOf(invite, now), invite.createdAt)

        private fun statusOf(invite: Invite, now: Instant): InviteStatus =
            if (invite.revokedAt != null) InviteStatus.Revoked
            else if (invite.expiresAt <= now) InviteStatus.Expired
            else if (invite.uses >= invite.maxUses) InviteStatus.UsedUp
            else InviteStatus.Active
    }
}

/** The response of making a link: the same as [InviteResponse], and the token, which is only known now. */
@Serializable
@JsonSchema.Title("OrgInvitesPostResponse")
class MadeInviteResponse(
    /** What to put in the link. It is only known now: only a hash of it is kept. */
    val token: String,
    val id: UUID,
    val role: MemberRole,
    val teamId: UUID?,
    val expiresAt: Instant,
    val maxUses: Int,
    val uses: Int,
    val status: InviteStatus,
    val createdAt: Instant,
) {
    companion object {
        fun from(token: String, invite: Invite, now: Instant): MadeInviteResponse {
            val r = InviteResponse.from(invite, now)
            return MadeInviteResponse(token, r.id, r.role, r.teamId, r.expiresAt, r.maxUses, r.uses, r.status, r.createdAt)
        }
    }
}

@Serializable
@JsonSchema.Title("OrgInvitesPostRequest")
class InviteRequest(
    /** What whoever joins is. A member if left out. */
    val role: MemberRole = MemberRole.Member,
    /** The team they are put in, if any. */
    val teamId: UUID? = null,
    /** How long it works for, from 1 to 30 days. 7 if left out. */
    val expiresInDays: Int = 7,
    /** How many people can join with it, from 1 to 100. 10 if left out. */
    val maxUses: Int = 10,
)
