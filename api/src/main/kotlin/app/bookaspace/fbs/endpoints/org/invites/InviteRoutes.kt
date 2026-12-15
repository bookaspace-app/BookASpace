package app.bookaspace.fbs.endpoints.org.invites

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.TenantInvite
import app.bookaspace.fbs.data.entities.TenantInvites
import app.bookaspace.fbs.endpoints.org.members.MemberChecks
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.tenancy.InviteTokens
import java.time.temporal.ChronoUnit
import java.util.UUID

private val postValidator =
    validator<PostRequest> {
        ruleFor(PostRequest::role) { isInEnum() }
        ruleFor(PostRequest::expiresInDays) { inclusiveBetween(1, 30) }
        ruleFor(PostRequest::maxUses) { inclusiveBetween(1, 100) }
    }

/** The invite links of an organisation, `/t/{slug}/Invites`, which only its admins make, see and stop. */
fun registerOrgInvites(r: Routes) {
    r.tenant {
        admin {
            get("/Invites") { listInvites() }
            post<PostRequest>("/Invites", postValidator) { makeInvite() }
            delete<DeleteRequest>("/Invites/{id}") { stopInvite() }
        }
    }
}

/** The invite links the organisation has made, the latest 100, and whether each still works. The links themselves aren't kept, only shown when made. */
private suspend fun EndpointContext<NoRequest>.listInvites() {
    val invites = core.db.select(TenantInvites, "WHERE TenantId = ? ORDER BY CreatedAt DESC LIMIT 100", tenant.id)
    val now = core.clock.instant()
    sendOk(invites.map { InviteResponse.from(it, now) })
}

/**
 * Makes a link for people to join with. Whoever uses it waits to be let in unless the organisation has turned that
 * off, so a link that is shared further than it should be exposes nothing.
 */
private suspend fun EndpointContext<PostRequest>.makeInvite() {
    val tenantId = tenant.id
    val now = core.clock.instant()

    if (!MemberChecks.unitIsIn(core.db, tenantId, req.unitId)) {
        addError(PostRequest::unitId, "That isn't one of this organisation's units.", "unit-unknown")
        return sendErrors(400)
    }

    val active = core.db.count("SELECT COUNT(*) FROM TenantInvite WHERE TenantId = ? AND RevokedAt IS NULL AND ExpiresAt > ? AND Uses < MaxUses", tenantId, now)
    if (active >= core.limits.maxActiveInvites) {
        addError("There can be ${core.limits.maxActiveInvites} invite links at a time. Revoke one that isn't needed.", "invite-limit")
        return sendErrors(403)
    }

    val token = InviteTokens.generate()
    val invite =
        TenantInvite(
            id = UUID.randomUUID(),
            tenantId = tenantId,
            tokenHash = InviteTokens.hash(token),
            role = req.role,
            unitId = req.unitId,
            expiresAt = now.plus(req.expiresInDays.toLong(), ChronoUnit.DAYS),
            maxUses = req.maxUses,
            createdByMemberId = member.id,
            createdAt = now,
        )
    core.db.insert(TenantInvites, invite)
    core.audit.write(
        tenantId,
        member.id,
        "invite.created",
        "Made an invite link to join as ${if (req.role == MemberRole.Admin) "an admin" else "a member"}, for ${req.expiresInDays} ${if (req.expiresInDays == 1) "day" else "days"} and up to ${req.maxUses} ${if (req.maxUses == 1) "person" else "people"}.",
        "invite",
        invite.id,
    )

    sendResponse(
        MadeInviteResponse(token, invite.id, invite.role, invite.unitId, invite.expiresAt, invite.maxUses, 0, InviteStatus.Active, invite.createdAt),
        201,
    )
}

/** Stops a link working. Those who joined with it stay. */
private suspend fun EndpointContext<DeleteRequest>.stopInvite() {
    val tenantId = tenant.id
    val id = req.id
    val now = core.clock.instant()
    if (!core.db.exists("SELECT 1 FROM TenantInvite WHERE Id = ? AND TenantId = ?", id, tenantId)) return sendNotFound()

    // One that is already revoked keeps the time it was
    val stopped = core.db.execute("UPDATE TenantInvite SET RevokedAt = ? WHERE Id = ? AND TenantId = ? AND RevokedAt IS NULL", now, id, tenantId)
    if (stopped > 0) {
        core.audit.write(tenantId, member.id, "invite.stopped", "Stopped an invite link.", "invite", id)
    }

    sendNoContent()
}
