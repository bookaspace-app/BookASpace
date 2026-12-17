package app.bookaspace.fbs.endpoints.org.members

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.tenancy.MemberPhones
import java.util.UUID

/** The members of an organisation, `/t/{slug}/Members`, which only its admins manage. */
fun registerOrgMembers(r: Routes) {
    r.tenant {
        admin {
            get<GetRequest>("/Members") { listMembers() }
            post<PostRequest>(
                "/Members",
                memberBodyValidator(PostRequest::displayName, PostRequest::role, PostRequest::notificationScope) {
                    ruleFor(PostRequest::phone) { notEmpty().withMessage("A phone number is needed, as it is how they are found when they sign in.") }
                },
            ) { addMember() }
            put<PutRequest>(
                "/Members/{id}",
                memberBodyValidator(PutRequest::displayName, PutRequest::role, PutRequest::notificationScope) {
                    ruleFor(PutRequest::membership) { isInEnum() }
                },
            ) { changeMember() }
        }
    }
}

/** Everyone in the organisation, for its admins to manage, including those waiting to be let in. */
private suspend fun EndpointContext<GetRequest>.listMembers() {
    val members =
        if (req.includeRemoved) core.db.select(TenantMembers, "WHERE TenantId = ? ORDER BY DisplayName", tenant.id)
        else core.db.select(TenantMembers, "WHERE TenantId = ? AND Status <> ? ORDER BY DisplayName", tenant.id, MemberStatus.Removed)

    sendOk(members.map(MemberResponse::from))
}

/**
 * Adds someone by phone number who hasn't signed in, such as a person carried over from before. They belong to the
 * organisation from the moment they sign in and claim it, which is what an account still to be matched is for.
 */
private suspend fun EndpointContext<PostRequest>.addMember() {
    val tenant = tenant
    val phone = MemberPhones.normalize(req.phone, tenant.defaultCountryCode)
    if (phone == null) {
        addError(PostRequest::phone, "That is not a phone number.", "phone-invalid")
        return sendErrors(400)
    }

    if (!MemberChecks.unitIsIn(core.db, tenant.id, req.unitId)) {
        addError(PostRequest::unitId, "That isn't one of this organisation's units.", "unit-unknown")
        return sendErrors(400)
    }

    core.quotas.checkMember(tenant.id)?.let { refusal ->
        addError(refusal.reason, refusal.code)
        return sendErrors(403)
    }

    val member =
        TenantMember(
            id = UUID.randomUUID(),
            tenantId = tenant.id,
            displayName = req.displayName.trim(),
            phone = phone,
            unitId = req.unitId,
            role = req.role,
            notificationScope = req.notificationScope,
            status = MemberStatus.Unclaimed,
            createdAt = core.clock.instant(),
        )

    try {
        core.db.insert(TenantMembers, member)
        core.audit.write(tenant.id, this.member.id, "member.added", "Added a person by their phone number.", "member", member.id)
    } catch (e: Exception) {
        if (!e.isDuplicate()) throw e
        addError(PostRequest::phone, "Someone in this organisation has that number already.", "phone-taken")
        return sendErrors(409)
    }

    sendResponse(MemberResponse.from(member), 201)
}

private sealed interface Changed {
    data object NotFound : Changed

    class Refused(val status: Int, val property: String?, val message: String, val code: String) : Changed

    class Done(val member: TenantMember) : Changed
}

/**
 * Changes a member: who they are, their unit, whether they are an admin, whose bookings they hear about, and whether they
 * are let in or removed, which is also how someone waiting for approval is approved or turned away.
 *
 * The organisation always keeps an admin: the change that would take the last one is refused.
 */
private suspend fun EndpointContext<PutRequest>.changeMember() {
    val tenant = tenant
    val tenantId = tenant.id
    val id = req.id
    val db = core.db

    var phone: String? = null
    if (!req.phone.isNullOrBlank()) {
        phone = MemberPhones.normalize(req.phone, tenant.defaultCountryCode)
        if (phone == null) {
            addError(PutRequest::phone, "That is not a phone number.", "phone-invalid")
            return sendErrors(400)
        }
    }

    if (!MemberChecks.unitIsIn(db, tenantId, req.unitId)) {
        addError(PutRequest::unitId, "That isn't one of this organisation's units.", "unit-unknown")
        return sendErrors(400)
    }

    val displayName = req.displayName.trim()
    val unitId = req.unitId
    val role = req.role
    val scope = req.notificationScope
    val actor = member.id

    val changed =
        try {
            db.legacyTransaction(retry = true) {
                // The admins are locked before anything is decided from them, or two admins making each other members
                // at the same moment would each see the other still there
                val admins = MemberChecks.lockActiveAdmins(db, tenantId)
                val before = db.selectOne(TenantMembers, "WHERE Id = ? AND TenantId = ? FOR UPDATE", id, tenantId) ?: return@legacyTransaction Changed.NotFound

                // Letting somebody back in is one more person, though they are on the list already
                if (before.status == MemberStatus.Removed && req.membership == MembershipState.In) {
                    core.quotas.checkMember(tenantId)?.let { refusal -> return@legacyTransaction Changed.Refused(403, null, refusal.reason, refusal.code) }
                }

                val status =
                    if (req.membership == MembershipState.Removed) MemberStatus.Removed else if (before.userId == null) MemberStatus.Unclaimed else MemberStatus.Active
                if (status == MemberStatus.Unclaimed && phone == null) {
                    return@legacyTransaction Changed.Refused(
                        400,
                        "phone",
                        "Someone who hasn't signed in yet is found by their phone number, so it can't be left out.",
                        "phone-needed",
                    )
                }

                val staysAnAdmin = status == MemberStatus.Active && role == MemberRole.Admin
                if (admins.any { it.id == id } && !staysAnAdmin && admins.size == 1) {
                    return@legacyTransaction Changed.Refused(409, null, "The organisation needs an admin, so the last one can't be made a member or removed.", "last-admin")
                }

                db.execute(
                    "UPDATE TenantMember SET DisplayName = ?, Phone = ?, UnitId = ?, Role = ?, NotificationScope = ?, Status = ? WHERE Id = ? AND TenantId = ?",
                    displayName,
                    phone,
                    unitId,
                    role,
                    scope,
                    status,
                    id,
                    tenantId,
                )
                MemberAudit.describe(before, status, displayName, phone, unitId, role, scope)?.let { (action, summary) ->
                    core.audit.write(tenantId, actor, action, summary, "member", id)
                }

                Changed.Done(before.copy(displayName = displayName, phone = phone, unitId = unitId, role = role, notificationScope = scope, status = status))
            }
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e
            addError(PutRequest::phone, "Someone in this organisation has that number already.", "phone-taken")
            return sendErrors(409)
        }

    when (changed) {
        Changed.NotFound -> sendNotFound()
        is Changed.Refused -> {
            if (changed.property == null) addError(changed.message, changed.code) else addError(PutRequest::phone, changed.message, changed.code)
            sendErrors(changed.status)
        }
        is Changed.Done -> sendOk(MemberResponse.from(changed.member))
    }
}
