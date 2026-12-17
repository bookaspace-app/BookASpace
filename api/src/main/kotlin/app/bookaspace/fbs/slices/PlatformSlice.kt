package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.health.DatabaseHealthCheck
import app.bookaspace.fbs.telemetry.DatabaseGauges

/**
 * What the platform keeps running in the background: the database gauges (the gauges of what is waiting to be sent and how many there are of what, registered on the
 * application's meter), and the database health check that `/health` answers with. Its plugins, routes (`/health`, the OpenAPI document and its page) and rate limits are
 * Ktor's (see `app/Module.kt`).
 */
class PlatformSlice(val core: CoreServices) : Slice() {
    val databaseGauges: DatabaseGauges by lazy { DatabaseGauges(core.metrics.meter, core.clock) }

    val health: DatabaseHealthCheck by lazy { DatabaseHealthCheck(core.db) }

    override fun backgroundJobs(): List<BackgroundJob> =
        listOf(BackgroundJob("database-gauges") { DatabaseGauges.keepUpToDate(databaseGauges, core.db, core.config) })

    override fun close() {
        // Only what was made has anything to free
        health.close()
        databaseGauges.close()
    }
}
