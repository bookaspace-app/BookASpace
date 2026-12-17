@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.fbs.endpoints.invites

import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.legacy.TenantInvites
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.legacy.Tenants
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.endpoints.org.invites.InviteResponse
import app.bookaspace.fbs.endpoints.org.invites.InviteStatus
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.RateLimitPolicies
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.json.UuidSerializer
import app.bookaspace.fbs.telemetry.tags
import app.bookaspace.fbs.tenancy.InviteTokens
import app.bookaspace.fbs.tenancy.MemberNames
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Invites.ByToken.Get.Request")
class GetRequest(var token: String = "")

@Serializable
class GetResponse(
    val organizationName: String,
    /** Whether they will wait for an admin to let them in. */
    val requiresApproval: Boolean,
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Invites.ByToken.Accept.Post.Request")
class AcceptRequest(
    var token: String = "",
    /** What they are called in the organisation. Their name with Clerk if left out. */
    var displayName: String? = null,
)

@Serializable
class AcceptResponse(
    val slug: String,
    val organizationName: String,
    /** `Pending` until an admin lets them in, or `Active`. */
    val status: MemberStatus,
)

private val acceptValidator = validator<AcceptRequest> { ruleFor(AcceptRequest::displayName) { maximumLength(200) } }

/** Looking at a link, and joining with it, `/Invites/{token}`: anyone signed in with Clerk, and as often as the join limit allows. */
fun registerInviteLinks(r: Routes) {
    r.clerk {
        get<GetRequest>("/Invites/{token}", policy = RateLimitPolicies.JOIN) { previewInvite() }
        post<AcceptRequest>("/Invites/{token}/Accept", acceptValidator, policy = RateLimitPolicies.JOIN) { acceptInvite() }
    }
}

/**
 * What a link is for, so somebody can see where they are joining before they do. A link that doesn't work, for
 * whatever reason, is not found, so they can't be told apart.
 */
private suspend fun EndpointContext<GetRequest>.previewInvite() {
    if (currentAccount() == null) return sendUnauthorized()

    val hash = InviteTokens.hash(req.token)
    val now = core.clock.instant()
    val invite = core.db.selectOne(TenantInvites, "WHERE TokenHash = ? AND RevokedAt IS NULL AND ExpiresAt > ? AND Uses < MaxUses", hash, now) ?: return sendNotFound()
    val tenant = core.db.selectOne(Tenants, "WHERE Id = ? AND Status = ?", invite.tenantId, TenantStatus.Active) ?: return sendNotFound()

    sendOk(GetResponse(tenant.name, tenant.requireApproval))
}

private enum class Joined { Yes, NoUsesLeft, AlreadyMember }

private fun EndpointContext<AcceptRequest>.count(outcome: String) = core.metrics.invitesUsed.add(1, tags("outcome" to outcome))

private suspend fun EndpointContext<AcceptRequest>.respond(tenant: Tenant, member: TenantMember) {
    if (member.status == MemberStatus.Removed) {
        addError("An admin removed you from this organization, so only an admin can let you back in.", "removed")
        return sendErrors(403)
    }

    sendOk(AcceptResponse(tenant.slug, tenant.name, member.status))
}

/**
 * Joins with a link. Somebody who is in already, or waiting, is told how things stand and nothing is used; somebody an
 * admin has removed can't join again with a link, only be let back in by an admin.
 */
private suspend fun EndpointContext<AcceptRequest>.acceptInvite() {
    val account = currentAccount() ?: return sendUnauthorized()
    val db = core.db

    val hash = InviteTokens.hash(req.token)
    val invite = db.selectOne(TenantInvites, "WHERE TokenHash = ?", hash)
    val tenant = if (invite == null) null else db.selectOne(Tenants, "WHERE Id = ? AND Status = ?", invite.tenantId, TenantStatus.Active)
    if (invite == null || tenant == null) {
        count("not_found")
        return sendNotFound()
    }

    val tenantId = invite.tenantId
    val accountId = account.id
    val existing = db.selectOne(TenantMembers, "WHERE TenantId = ? AND UserId = ?", tenantId, accountId)
    if (existing != null) {
        count("already_in")
        return respond(tenant, existing)
    }

    val now = core.clock.instant()
    if (InviteResponse.statusOf(invite, now) != InviteStatus.Active) {
        count("unusable")
        return sendNotFound()
    }

    core.quotas.checkMember(tenantId)?.let { refusal ->
        count("full")
        addError(refusal.reason, refusal.code)
        return sendErrors(403)
    }

    val member =
        TenantMember(
            id = UUID.randomUUID(),
            tenantId = tenantId,
            userId = accountId,
            displayName = if (req.displayName.isNullOrBlank()) MemberNames.of(account) ?: "Member" else req.displayName!!.trim(),
            unitId = invite.unitId,
            role = invite.role,
            status = if (tenant.requireApproval) MemberStatus.Pending else MemberStatus.Active,
            createdAt = now,
        )

    val inviteId = invite.id
    val joined =
        try {
            db.legacyTransaction(retry = true) {
                // A use is taken in the same statement that checks there is one left, so however many are joining
                // at the same moment, no more than the link allows get in
                val taken = db.execute("UPDATE TenantInvite SET Uses = Uses + 1 WHERE Id = ? AND RevokedAt IS NULL AND ExpiresAt > ? AND Uses < MaxUses", inviteId, now)
                if (taken == 0) return@legacyTransaction Joined.NoUsesLeft

                db.insert(TenantMembers, member)
                core.audit.write(
                    member.tenantId,
                    member.id,
                    "member.joined",
                    if (member.status == MemberStatus.Pending) "Joined with an invite link, and is waiting to be let in." else "Joined with an invite link.",
                    "member",
                    member.id,
                )
                Joined.Yes
            }
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e
            // The same person joining twice at the same moment: the other went first, and used the only use
            Joined.AlreadyMember
        }

    when (joined) {
        Joined.NoUsesLeft -> {
            // Somebody else took the last use at the same moment
            count("unusable")
            return sendNotFound()
        }
        Joined.AlreadyMember -> {
            count("already_in")
            val other = db.selectOne(TenantMembers, "WHERE TenantId = ? AND UserId = ?", tenantId, accountId)
            return respond(tenant, other ?: member)
        }
        Joined.Yes -> {}
    }

    count(if (member.status == MemberStatus.Pending) "waiting" else "joined")
    respond(tenant, member)
}
