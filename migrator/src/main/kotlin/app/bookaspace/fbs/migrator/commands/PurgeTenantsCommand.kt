package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.tenancy.PurgeOutcome
import app.bookaspace.fbs.tenancy.TenantPurges
import java.time.Instant
import org.slf4j.LoggerFactory

class PurgeTenantsCommand(db: Database) {
    private val logger = LoggerFactory.getLogger(PurgeTenantsCommand::class.java)
    private val purges = TenantPurges(db)

    /**
     * Deletes for good the organisations that an admin asked to be deleted, and whose time to change their minds has passed,
     * and everything of them: bookings, people, facilities, links and history. Accounts stay. Run it on a schedule. Exits with 1
     * if `--tenant` is given and that one can't be deleted (there is no such organisation, it isn't to be deleted, or it isn't time).
     *
     * @param tenant Only this one, by its slug.
     * @param early Delete it before the time is up. Only for one that an admin has asked to be deleted, and for when somebody has to be erased sooner.
     * @param dryRun Say what would be deleted, and delete nothing.
     */
    suspend fun purge(tenant: String? = null, early: Boolean = false, dryRun: Boolean = false): Int {
        val now = Instant.now()
        if (tenant == null && early) {
            logger.error("--early is for one organisation, which is named with --tenant.")
            return 1
        }

        val slugs = if (tenant == null) purges.due(now) else listOf(tenant)
        if (slugs.isEmpty()) {
            logger.info("No organisation is due to be deleted.")
        }

        for (slug in slugs) {
            val result = purges.purge(slug, now, early, dryRun)
            when (result.outcome) {
                PurgeOutcome.Purged ->
                    logger.info(
                        "{} {}: {}.",
                        if (dryRun) "Would delete" else "Deleted",
                        slug,
                        result.deleted.filter { it.value > 0 }.map { "${it.value} ${it.key}" }.joinToString(", "),
                    )
                PurgeOutcome.NotFound -> {
                    logger.error("There is no organisation {}.", slug)
                    return 1
                }
                else ->
                    if (tenant != null) {
                        logger.error("{} isn't to be deleted, or it isn't time yet. An admin asks for it to be deleted, and it can be from the day given in its deletion.", tenant)
                        return 1
                    }
            }
        }

        return 0
    }

    companion object {
        const val DESCRIPTION =
            "Deletes for good the organisations that an admin asked to be deleted, and whose time to change their minds has passed, and everything of them: " +
                "bookings, people, facilities, links and history. Accounts stay. Run it on a schedule. Exits with 1 if --tenant is given and that one can't " +
                "be deleted (there is no such organisation, it isn't to be deleted, or it isn't time)."
    }
}
