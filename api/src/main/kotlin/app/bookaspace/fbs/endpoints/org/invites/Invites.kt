@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.fbs.endpoints.org.invites

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.TenantInvite
import app.bookaspace.fbs.json.InstantSerializer
import app.bookaspace.fbs.json.UuidSerializer
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
enum class InviteStatus {
    Active,
    Expired,
    Revoked,
    UsedUp,
}

@Serializable
class InviteResponse(
    val id: UUID,
    val role: MemberRole,
    val unitId: UUID?,
    val expiresAt: Instant,
    val maxUses: Int,
    val uses: Int,
    val status: InviteStatus,
    val createdAt: Instant,
) {
    companion object {
        fun from(invite: TenantInvite, now: Instant) =
            InviteResponse(invite.id, invite.role, invite.unitId, invite.expiresAt, invite.maxUses, invite.uses, statusOf(invite, now), invite.createdAt)

        fun statusOf(invite: TenantInvite, now: Instant): InviteStatus =
            if (invite.revokedAt != null) InviteStatus.Revoked
            else if (invite.expiresAt <= now) InviteStatus.Expired
            else if (invite.uses >= invite.maxUses) InviteStatus.UsedUp
            else InviteStatus.Active
    }
}

/** The response of making a link: the same as [InviteResponse], and the token, which is only known now. (The C# `Response : InviteResponse`; the derived property comes first, as System.Text.Json writes it.) */
@Serializable
class MadeInviteResponse(
    /** What to put in the link. It is only known now: only a hash of it is kept. */
    val token: String,
    val id: UUID,
    val role: MemberRole,
    val unitId: UUID?,
    val expiresAt: Instant,
    val maxUses: Int,
    val uses: Int,
    val status: InviteStatus,
    val createdAt: Instant,
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Invites.Post.Request")
class PostRequest(
    /** What whoever joins is. A member if left out. */
    var role: MemberRole = MemberRole.Member,
    /** The unit they are put in, if any. */
    var unitId: UUID? = null,
    /** How long it works for, from 1 to 30 days. 7 if left out. */
    var expiresInDays: Int = 7,
    /** How many people can join with it, from 1 to 100. 10 if left out. */
    var maxUses: Int = 10,
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Invites.ById.Delete.Request")
class DeleteRequest(var id: UUID = UUID(0, 0))
