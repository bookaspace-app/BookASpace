package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.legacy.Tenants
import app.bookaspace.fbs.http.PreProcessor
import app.bookaspace.fbs.http.RequestScope

/**
 * Finds the organisation in the address, and the member of it who is making the request, before anything else
 * in the endpoint runs. The endpoint is then only reached by an active member. It takes the organisation
 * from [RequestScope.tenantContext], and does not take it from anything the caller sends.
 *
 * An endpoint for an organisation is in `routes.tenant { }`, which has `/t/{slug}` at the start of its path and this before it.
 * [RequireAdmin] goes after it when only admins can use the endpoint (`admin { }`).
 *
 * Someone who isn't a member, or has left, is told there is no such organisation, the same as for one that
 * doesn't exist, so addresses can't be tried to find which do.
 */
class ResolveTenant(private val core: CoreServices) : PreProcessor {
    override suspend fun process(scope: RequestScope): Boolean {
        val account = scope.currentAccount.get()
        if (account == null) {
            scope.sendStatus(401)
            return false
        }

        val db = core.db
        val slug = scope.routeValues["slug"]
        // The slug is looked up as it is written: the column is case-sensitive (utf8mb4_bin)
        val tenant = if (slug == null) null else db.selectOne(Tenants, "WHERE Slug = ?", slug)
        val member = if (tenant == null) null else db.selectOne(TenantMembers, "WHERE TenantId = ? AND UserId = ?", tenant.id, account.id)

        if (tenant == null || member == null || member.status == MemberStatus.Removed) {
            scope.sendStatus(404)
            return false
        }

        if (member.status == MemberStatus.Pending) {
            scope.sendProblem(403, "Waiting for approval", "An admin has to let you in first.", "pending")
            return false
        }

        if (member.status == MemberStatus.Active && tenant.status == TenantStatus.PendingDeletion) {
            scope.sendProblem(
                403,
                "Scheduled for deletion",
                "An admin asked for this organisation to be deleted, and it can be restored until then.",
                "pending-deletion",
            )
            return false
        }

        if (member.status != MemberStatus.Active || tenant.status != TenantStatus.Active) {
            scope.sendProblem(403, "Not available", "This organisation is not available.", "unavailable")
            return false
        }

        scope.tenantContext = LegacyTenantContext(tenant, member, account)
        return true
    }
}

/**
 * For what only an admin of the organisation can do. It has to come after [ResolveTenant], which is
 * what finds out who is making the request.
 */
class RequireAdmin : PreProcessor {
    override suspend fun process(scope: RequestScope): Boolean {
        if (scope.responded) return false
        val context = scope.tenantContext ?: throw IllegalStateException("RequireAdmin has to come after ResolveTenant.")
        if (!context.isAdmin) {
            scope.sendProblem(403, "Admins only", "Only an admin can do this.", "admin-only")
            return false
        }

        return true
    }
}
