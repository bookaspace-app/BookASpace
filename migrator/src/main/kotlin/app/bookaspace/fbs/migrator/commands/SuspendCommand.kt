package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.tenancy.SuspensionOutcome
import app.bookaspace.fbs.tenancy.TenantSuspensions
import org.slf4j.LoggerFactory

class SuspendCommand(db: Database) {
    private val logger = LoggerFactory.getLogger(SuspendCommand::class.java)
    private val suspensions = TenantSuspensions(db)

    /**
     * Stops an organisation being used: nobody in it can, its admins included, and nobody can join it with a link. Nothing is
     * deleted, and `unsuspend` undoes it. Exits with 1 if there is no such organisation.
     *
     * @param tenant The slug of the organisation.
     */
    suspend fun suspend(tenant: String): Int = set(tenant, true)

    /**
     * Lets an organisation that was suspended be used again. Exits with 1 if there is no such organisation.
     *
     * @param tenant The slug of the organisation.
     */
    suspend fun unsuspend(tenant: String): Int = set(tenant, false)

    private suspend fun set(tenant: String, suspended: Boolean): Int =
        when (suspensions.set(tenant, suspended)) {
            SuspensionOutcome.Changed -> {
                logger.info("{} is {}.", tenant, if (suspended) "suspended" else "active again")
                0
            }
            SuspensionOutcome.AlreadyThatWay -> {
                logger.info("{} was {} already.", tenant, if (suspended) "suspended" else "active")
                0
            }
            SuspensionOutcome.PendingDeletion -> {
                logger.error("{} is scheduled for deletion, so it can't be suspended or made active: its admins can restore it, and purge-tenants deletes it.", tenant)
                1
            }
            else -> {
                logger.error("There is no organisation {}.", tenant)
                1
            }
        }

    companion object {
        const val SUSPEND_DESCRIPTION =
            "Stops an organisation being used: nobody in it can, its admins included, and nobody can join it with a link. Nothing is deleted, " +
                "and unsuspend undoes it. Exits with 1 if there is no such organisation."
        const val UNSUSPEND_DESCRIPTION = "Lets an organisation that was suspended be used again. Exits with 1 if there is no such organisation."
    }
}
