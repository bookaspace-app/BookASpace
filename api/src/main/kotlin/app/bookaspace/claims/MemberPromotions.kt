package app.bookaspace.claims

import app.bookaspace.data.Database
import app.bookaspace.members.MemberRepository
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.tenancy.MemberPhones
import app.bookaspace.tenants.TenantRepository
import java.time.Clock

enum class PromotionOutcome {
    Promoted,
    AlreadyAdmin,
    NoSuchOrganization,
    NoSuchMember,

    /** The member hasn't claimed yet (still unclaimed), is waiting for approval, or was removed. */
    NotActive,
}

/**
 * Makes an active member an admin, for whoever runs the system (the `promote-admin` command). A claim always gives the role
 * Member (see [MemberClaims]), and only admins can promote in the app, so this is how an imported organisation
 * gets its first admins back.
 */
class MemberPromotions(db: Database, private val clock: Clock = Clock.systemUTC()) {
    private val tenants = TenantRepository(db)
    private val members = MemberRepository(db)

    suspend fun promote(tenantSlug: String, phone: String): PromotionOutcome {
        val tenant = tenants.findBySlug(tenantSlug) ?: return PromotionOutcome.NoSuchOrganization

        // Without a "+", a number could be local ("9123 4567") or already have the calling code, as the old sheet wrote it
        // ("6591234567"). Look for both; if they match two different members, it is not clear who was meant.
        val digits = phone.filter { it in '0'..'9' }
        val asTyped = MemberPhones.normalize(phone, tenant.defaultCountryCode)
        val asInSheet = if (digits.isEmpty()) null else "+$digits"
        val candidates = listOfNotNull(asTyped, asInSheet).distinct()
        val matches = if (candidates.isEmpty()) emptyList() else members.findByPhones(tenant.id, candidates)
        val member = matches.singleOrNull() ?: return PromotionOutcome.NoSuchMember

        if (member.status != MemberStatus.Active) return PromotionOutcome.NotActive
        if (member.role == MemberRole.Admin) return PromotionOutcome.AlreadyAdmin

        members.save(member.copy(role = MemberRole.Admin, updatedAt = clock.instant()))
        return PromotionOutcome.Promoted
    }
}
