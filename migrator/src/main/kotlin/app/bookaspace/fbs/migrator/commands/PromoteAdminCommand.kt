package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.claims.MemberPromotions
import app.bookaspace.fbs.claims.PromotionOutcome
import app.bookaspace.fbs.data.Database
import org.slf4j.LoggerFactory

class PromoteAdminCommand(db: Database) {
    private val logger = LoggerFactory.getLogger(PromoteAdminCommand::class.java)
    private val promotions = MemberPromotions(db)

    /**
     * Makes a member an admin of an organisation. Claiming never gives admin rights, so after Cutover 2 this is how the old
     * admins get them back (docs/runbooks/cutover-2-accounts.md). The member must have claimed first. Exits with 1 if it
     * couldn't be done.
     *
     * @param tenant The slug of the organisation.
     * @param phone The member's phone number: +6591234567, 6591234567 (as in the old sheet) or 9123 4567 (local).
     */
    suspend fun promote(tenant: String, phone: String): Int =
        when (promotions.promote(tenant, phone)) {
            PromotionOutcome.Promoted -> {
                logger.info("{} is now an admin of {}.", phone, tenant)
                0
            }
            PromotionOutcome.AlreadyAdmin -> {
                logger.info("{} is an admin of {} already.", phone, tenant)
                0
            }
            PromotionOutcome.NoSuchOrganization -> {
                logger.error("There is no organisation {}.", tenant)
                1
            }
            PromotionOutcome.NoSuchMember -> {
                logger.error("There is nobody in {} with the number {}.", tenant, phone)
                1
            }
            else -> {
                logger.error("{} in {} hasn't claimed yet, is waiting for approval, or was removed.", phone, tenant)
                1
            }
        }

    companion object {
        const val DESCRIPTION =
            "Makes a member an admin of an organisation. Claiming never gives admin rights, so after Cutover 2 this is how the old admins get them back " +
                "(docs/runbooks/cutover-2-accounts.md). The member must have claimed first. Exits with 1 if it couldn't be done."
    }
}
