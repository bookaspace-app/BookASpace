package app.bookaspace.fbs.calendarsync

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.CalendarConnectionStatus
import app.bookaspace.fbs.outbox.OutboxOptions
import app.bookaspace.fbs.outbox.OutboxSignal
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.slf4j.LoggerFactory
import kotlin.coroutines.coroutineContext

/**
 * The `CalendarSync` section of the configuration.
 *
 * @property initialDelay How long after starting it first checks, so a deploy isn't also a burst of calendar traffic.
 * @property interval How often it checks that every booking is in the calendar as it is now.
 */
class CalendarSyncOptions(val initialDelay: Duration = Duration.ofMinutes(2), val interval: Duration = Duration.ofHours(24)) {
    companion object {
        fun from(config: Configuration): CalendarSyncOptions {
            val s = config.section("CalendarSync")
            val d = CalendarSyncOptions()
            return CalendarSyncOptions(s.getDuration("InitialDelay", d.initialDelay), s.getDuration("Interval", d.interval))
        }
    }
}

/**
 * Now and then checks that each tenant's calendar has every booking as it is now, and sends those that it
 * doesn't, such as when Google was down for longer than the outbox keeps trying.
 */
class CalendarReconciler(
    private val db: Database,
    private val signal: OutboxSignal,
    private val outbox: OutboxOptions,
    private val options: CalendarSyncOptions,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(CalendarReconciler::class.java)

    /** Checks after the initial delay and then every interval, until the coroutine is cancelled (`ExecuteAsync`). */
    suspend fun run() {
        delay(options.initialDelay.toMillis())
        while (coroutineContext.isActive) {
            try {
                runOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                log.error("Checking the calendars failed, and will be tried again", e)
            }

            delay(options.interval.toMillis())
        }
    }

    /** @return How many bookings were found to be out of date. */
    suspend fun runOnce(): Int {
        val onlyTenant = outbox.tenantId
        val tenantIds =
            if (onlyTenant == null) {
                db.query("SELECT TenantId FROM CalendarConnection WHERE Status = ?", CalendarConnectionStatus.Active) { it.uuid("TenantId") }
            } else {
                db.query("SELECT TenantId FROM CalendarConnection WHERE Status = ? AND TenantId = ?", CalendarConnectionStatus.Active, onlyTenant) { it.uuid("TenantId") }
            }

        var total = 0
        for (tenantId in tenantIds) {
            val count = CalendarSyncPlanner.enqueueOutOfDate(db, signal, tenantId, clock = clock)
            if (count > 0) {
                log.info("Sending {} bookings to tenant {}'s calendar that were out of date", count, tenantId)
            }

            total += count
        }

        return total
    }
}
