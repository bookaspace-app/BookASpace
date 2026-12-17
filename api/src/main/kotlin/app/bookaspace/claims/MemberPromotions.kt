package app.bookaspace.claims

import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.tenancy.MemberPhones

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
class MemberPromotions(db: Database) {
    private val repos = Repositories(db)

    suspend fun promote(tenantSlug: String, phone: String): PromotionOutcome {
        val tenant = repos.tenants.findBySlug(tenantSlug) ?: return PromotionOutcome.NoSuchOrganization

        val tenantId = tenant.id
        // Without a "+", a number could be local ("9123 4567") or already have the calling code, as the old sheet wrote it
        // ("6591234567"). Look for both; if they match two different members, it is not clear who was meant.
        val digits = phone.filter { it in '0'..'9' }
        val asTyped = MemberPhones.normalize(phone, tenant.defaultCountryCode)
        val asInSheet = if (digits.isEmpty()) null else "+$digits"
        val candidates = listOfNotNull(asTyped, asInSheet).distinct()
        val matches = candidates.mapNotNull { repos.members.findByPhone(tenantId, it) }.distinctBy { it.id }
        val member = (if (matches.size == 1) matches[0] else null) ?: return PromotionOutcome.NoSuchMember

        if (member.status != MemberStatus.Active) return PromotionOutcome.NotActive
        if (member.role == MemberRole.Admin) return PromotionOutcome.AlreadyAdmin

        repos.members.save(member.copy(role = MemberRole.Admin, updatedAt = java.time.Instant.now()))
        return PromotionOutcome.Promoted
    }
}
