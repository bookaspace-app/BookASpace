package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.UserAccount

/**
 * The old form of [TenantContext], for the endpoints that are not on Ktor routes yet. Which organisation a request is for, and who in it is making it. Set once, before the endpoint runs, by what resolves `/t/{slug}`
 * ([ResolveTenant]), so endpoints never work out either for themselves, or take one from the request body.
 *
 * @property member Who is making the request, which is an active member of [tenant].
 */
class LegacyTenantContext(val tenant: Tenant, val member: TenantMember, val account: UserAccount) {
    val isAdmin: Boolean get() = member.role == MemberRole.Admin
}
