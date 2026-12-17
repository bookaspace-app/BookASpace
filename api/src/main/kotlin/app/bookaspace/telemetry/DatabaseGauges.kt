package app.bookaspace.telemetry

import app.bookaspace.config.Configuration
import app.bookaspace.data.Database
import app.bookaspace.members.MemberRepository
import app.bookaspace.members.MemberStatus
import app.bookaspace.outbox.OutboxRepository
import app.bookaspace.tenants.CalendarConnectionStatus
import app.bookaspace.tenants.TenantRepository
import app.bookaspace.tenants.TenantStatus
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.metrics.Meter
import io.opentelemetry.api.metrics.ObservableLongMeasurement
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory

/** What is in the database that is worth watching, as of the last time it was looked at. */
class DatabaseSnapshot(
    val outboxDueByType: Map<String, Long>,
    val outboxOldestDueSeconds: Map<String, Double>,
    val outboxDeadByType: Map<String, Long>,
    val outboxHeld: Long,
    val tenants: Map<String, Long>,
    val members: Map<String, Long>,
    val calendars: Map<String, Long>,
) {
    companion object {
        val EMPTY = DatabaseSnapshot(emptyMap(), emptyMap(), emptyMap(), 0, emptyMap(), emptyMap(), emptyMap())
    }
}

/**
 * Gauges for the backlog waiting to be sent (how much, and for how long), how many messages have been given up on,
 * and how many organisations, people and calendars are in each state. A background read fills them ([refresh]), so a scrape
 * does not query the database. Every instance reports the same numbers. With more than one, take the largest.
 * Adding them counts each row once per instance.
 *
 * The gauges are registered on [meter] when this is made, and say nothing until there has been a look.
 */
class DatabaseGauges(meter: Meter, private val clock: Clock = Clock.systemUTC()) : AutoCloseable {
    @Volatile
    private var current: DatabaseSnapshot = DatabaseSnapshot.EMPTY

    /** The latest look. Nothing is reported until there has been one. */
    val snapshot: DatabaseSnapshot get() = current

    private val registrations = mutableListOf<AutoCloseable>()

    init {
        fun longs(name: String, unit: String, description: String, tag: String, values: () -> Map<String, Long>) {
            registrations +=
                meter.gaugeBuilder(name).ofLongs().setUnit(unit).setDescription(description).buildWithCallback { m ->
                    for ((key, value) in values()) m.record(value, Attributes.of(AttributeKey.stringKey(tag), key))
                }
        }

        longs("bookaspace.outbox.pending", "{message}", "Messages due to be handled and not handled yet, by type", "type") { current.outboxDueByType }
        registrations +=
            meter.gaugeBuilder("bookaspace.outbox.oldest_due.age").setUnit("s")
                .setDescription("How long ago the oldest message that is due should have been handled, by type. Growing means what is sent is not getting there")
                .buildWithCallback { m ->
                    for ((key, value) in current.outboxOldestDueSeconds) m.record(value, Attributes.of(AttributeKey.stringKey("type"), key))
                }
        longs("bookaspace.outbox.dead", "{message}", "Messages given up on and kept to see what failed, by type. Anything but 0 needs looking at", "type") { current.outboxDeadByType }
        registrations +=
            meter.gaugeBuilder("bookaspace.outbox.held").ofLongs().setUnit("{message}")
                .setDescription("Messages waiting because their organisation is suspended, or is to be deleted")
                .buildWithCallback { m: ObservableLongMeasurement -> m.record(current.outboxHeld) }
        longs("bookaspace.tenants", "{tenant}", "Organisations, by status", "status") { current.tenants }
        longs("bookaspace.members", "{member}", "People in organisations, by status", "status") { current.members }
        longs("bookaspace.calendar.connections", "{connection}", "Calendars connected, by status. Failed ones are not sent to until put right", "status") { current.calendars }
    }

    /** Looks in the database, and keeps what it found for the gauges. */
    suspend fun refresh(db: Database) {
        val now = clock.instant()
        val outbox = OutboxRepository(db)
        // What is due and is not held by a suspended organisation, which is what is late if it is old
        val due = outbox.dueByType(now)
        val held = outbox.heldCount()
        val dead = outbox.deadByType()
        val tenants = TenantRepository(db)

        // Every state is reported, including when there is none, so that a line doesn't disappear when it goes to 0
        current =
            DatabaseSnapshot(
                due.associate { it.type to it.count },
                due.associate { it.type to maxOf(0.0, Duration.between(it.oldest ?: now, now).toNanos() / 1e9) },
                dead.associate { it.type to it.count },
                held,
                every<TenantStatus>(tenants.countByStatus()),
                every<MemberStatus>(MemberRepository(db).countByStatus()),
                every<CalendarConnectionStatus>(tenants.calendarConnectionCountByStatus()),
            )
    }

    private inline fun <reified T : Enum<T>> every(counts: Map<T, Long>): Map<String, Long> = enumValues<T>().associate { it.name to (counts[it] ?: 0L) }

    override fun close() {
        registrations.forEach { it.close() }
    }

    companion object {
        private val log = LoggerFactory.getLogger(DatabaseGauges::class.java)

        /**
         * Keeps [gauges] up to date, until cancelled: a look straight away, and then one every `Metrics:DatabaseGauges:Interval` (30 seconds unless it says
         * otherwise). Zero or less turns it off, which is what the tests do so that they don't overwrite each other's.
         */
        suspend fun keepUpToDate(gauges: DatabaseGauges, db: Database, config: Configuration) {
            val interval = config.getDuration("Metrics:DatabaseGauges:Interval", Duration.ofSeconds(30))
            if (interval <= Duration.ZERO) return

            while (true) {
                try {
                    gauges.refresh(db)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The database being away is what the health check is for: the last look stays, and is looked for again
                    log.warn("Looking at the database for the gauges failed, and will be tried again", e)
                }

                delay(interval.toMillis())
            }
        }
    }
}
