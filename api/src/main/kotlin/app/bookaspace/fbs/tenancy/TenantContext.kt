package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.accounts.Account
import app.bookaspace.fbs.members.Member
import app.bookaspace.fbs.tenants.Tenant

/**
 * Which organisation a request is for, and who in it is making it. Set once, before the route runs, by [TenantAccess], so routes never work out either for
 * themselves, or take one from the request body.
 *
 * @property member Who is making the request, which is an active member of [tenant].
 */
class TenantContext(val tenant: Tenant, val member: Member, val account: Account) {
    val isAdmin: Boolean get() = member.isAdmin
}
