package app.bookaspace.migrator.commands

import app.bookaspace.data.Repositories
import app.bookaspace.tenancy.TenantSuspensions
import org.slf4j.LoggerFactory
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class ListTenantsCommand(repos: Repositories) {
    private val logger = LoggerFactory.getLogger(ListTenantsCommand::class.java)
    private val suspensions = TenantSuspensions(repos)

    /** Lists the organisations, the newest first, with their status, how many people they have and how many bookings they made in the last day. */
    suspend fun list(): Int {
        for (tenant in suspensions.list()) {
            logger.info(
                "{} ({}): {}, {} people, {} bookings in the last day, made {}",
                tenant.slug,
                tenant.name,
                tenant.status,
                tenant.people,
                tenant.bookingsInLastDay,
                UNIVERSAL.format(tenant.createdAt),
            )
        }

        return 0
    }

    companion object {
        const val DESCRIPTION = "Lists the organisations, the newest first, with their status, how many people they have and how many bookings they made in the last day."

        /** `2026-01-02 03:04:05Z`. */
        private val UNIVERSAL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss'Z'").withZone(ZoneOffset.UTC)
    }
}
