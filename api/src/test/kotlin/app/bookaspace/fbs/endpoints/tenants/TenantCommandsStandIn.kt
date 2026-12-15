package app.bookaspace.fbs.endpoints.tenants

import app.bookaspace.fbs.tenancy.PurgeOutcome
import app.bookaspace.fbs.tenancy.SuspensionOutcome
import app.bookaspace.fbs.tenancy.TenantPurges
import app.bookaspace.fbs.tenancy.TenantSuspensions
import java.time.Instant

/**
 * What `SuspendCommand`, `ListTenantsCommand` and `PurgeTenantsCommand` of the migrator do with [TenantSuspensions] and [TenantPurges], and the exit
 * codes they answer with, written out here because the tests of the API cannot reach the migrator (it depends on the API). The commands are the
 * migrator's to port: when they are, these tests should be pointed at them (the logic below is the C# commands', line for line, without the logging).
 */
internal class SuspendCommandStandIn(private val suspensions: TenantSuspensions) {
    suspend fun suspendTenant(tenant: String): Int = set(tenant, true)

    suspend fun unsuspendTenant(tenant: String): Int = set(tenant, false)

    private suspend fun set(tenant: String, suspended: Boolean): Int =
        when (suspensions.set(tenant, suspended)) {
            SuspensionOutcome.Changed -> 0
            SuspensionOutcome.AlreadyThatWay -> 0
            SuspensionOutcome.PendingDeletion -> 1
            else -> 1
        }
}

internal class ListTenantsCommandStandIn(private val suspensions: TenantSuspensions) {
    suspend fun list(): Int {
        suspensions.list()
        return 0
    }
}

internal class PurgeTenantsCommandStandIn(private val purges: TenantPurges) {
    suspend fun purge(tenant: String? = null, early: Boolean = false, dryRun: Boolean = false): Int {
        val now = Instant.now()
        if (tenant == null && early) return 1

        val slugs = if (tenant == null) purges.due(now) else listOf(tenant)
        for (slug in slugs) {
            val result = purges.purge(slug, now, early, dryRun)
            when (result.outcome) {
                PurgeOutcome.Purged -> Unit
                PurgeOutcome.NotFound -> return 1
                else -> if (tenant != null) return 1
            }
        }

        return 0
    }
}
