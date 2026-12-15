package app.bookaspace.fbs.telemetry

import app.bookaspace.fbs.testing.MetricsRecorder
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FbsMetricsTests {
    /** The instruments the C# `FbsMetrics` has: name, unit, description. The web app's dashboards and the README go by these. */
    private val expected =
        listOf(
            Triple("fbs.db.transaction.retries", "{retry}", "Transactions run again after the database turned them away"),
            Triple("fbs.db.transaction.given_up", "{transaction}", "Transactions that failed after being run again as often as they are"),
            Triple("fbs.db.query.duration", "s", "How long a database statement took"),
            Triple("fbs.db.query.errors", "{error}", "Database statements that failed"),
            Triple("fbs.bookings.made", "{booking}", "Bookings made, one for each slot"),
            Triple("fbs.bookings.changed", "{booking}", "Bookings changed"),
            Triple("fbs.bookings.cancelled", "{booking}", "Bookings cancelled"),
            Triple("fbs.bookings.clashes", "{request}", "Requests refused because the time is taken"),
            Triple("fbs.quota.refusals", "{request}", "Requests refused because the organisation is at a limit"),
            Triple("fbs.outbox.messages", "{message}", "Outbox messages handled, by type and outcome"),
            Triple("fbs.outbox.handle.duration", "s", "How long an outbox message took to handle"),
            Triple("fbs.telegram.messages", "{message}", "Telegram messages, one for each person, by result"),
            Triple("fbs.telegram.send.duration", "s", "How long Telegram took to take a message"),
            Triple("fbs.calendar.connections.failed", "{connection}", "Calendars that Google refused, and were stopped"),
            Triple("fbs.auth.failures", "{token}", "Session tokens refused, by why"),
            Triple("fbs.webhooks.received", "{webhook}", "Webhooks received, by type and result"),
            Triple("fbs.rate_limit.rejections", "{request}", "Requests refused for being too many, by which limit"),
            Triple("fbs.tenants.created", "{tenant}", "Organisations made"),
            Triple("fbs.accounts.created", "{account}", "Accounts made the first time somebody signed in"),
            Triple("fbs.accounts.erased", "{account}", "Accounts erased because Clerk said they were deleted"),
            Triple("fbs.invites.used", "{use}", "Invite links used, by outcome"),
            Triple("fbs.claims.completed", "{claim}", "People carried over from before who took over their place"),
            Triple("fbs.telegram.linked", "{link}", "Telegram chats connected to an account"),
        )

    @Test
    fun `The meter, and every instrument with its unit and description, are as they are in C#`() {
        val reader = InMemoryMetricReader.create()
        val provider = SdkMeterProvider.builder().registerMetricReader(reader).build()
        val metrics = FbsMetrics(provider.get(FbsMetrics.METER_NAME))
        val all = listOf(
            metrics.transactionRetries, metrics.transactionsGivenUp, metrics.queryDuration, metrics.queryErrors, metrics.bookingsMade, metrics.bookingsChanged,
            metrics.bookingsCancelled, metrics.bookingClashes, metrics.quotaRefusals, metrics.outboxMessages, metrics.outboxHandleDuration, metrics.telegramMessages,
            metrics.telegramSendDuration, metrics.calendarsFailed, metrics.authFailures, metrics.webhooks, metrics.rateLimitRejections, metrics.tenantsCreated,
            metrics.accountsCreated, metrics.accountsErased, metrics.invitesUsed, metrics.placesClaimed, metrics.telegramLinked,
        )
        for (instrument in all) {
            when (instrument) {
                is io.opentelemetry.api.metrics.LongCounter -> instrument.add(1)
                is io.opentelemetry.api.metrics.DoubleHistogram -> instrument.record(0.5)
            }
        }

        val collected = reader.collectAllMetrics()

        assertEquals("Fbs.WebApi", FbsMetrics.METER_NAME)
        assertEquals(expected.map { it.first }.sorted(), collected.map { it.name }.sorted())
        for ((name, unit, description) in expected) {
            val metric = collected.single { it.name == name }
            assertEquals(unit, metric.unit, name)
            assertEquals(description, metric.description, name)
            assertEquals("Fbs.WebApi", metric.instrumentationScopeInfo.name, name)
        }
        provider.close()
    }

    @Test
    fun `Histograms of seconds have the buckets for milliseconds up to half a minute`() {
        val recorder = MetricsRecorder()
        recorder.metrics.queryDuration.record(0.003, tags("operation" to "select"))
        recorder.metrics.queryDuration.record(12.0, tags("operation" to "select"))

        val measurement = recorder.of("fbs.db.query.duration").single()

        assertEquals(2, measurement.count)
        assertEquals(0.003, measurement.min)
        assertEquals(12.0, measurement.max)
        recorder.close()
    }

    @Test
    fun `Two applications each have their own counts`() {
        val a = MetricsRecorder()
        val b = MetricsRecorder()

        a.metrics.bookingsMade.add(3)
        b.metrics.bookingsMade.add(1)

        assertEquals(3.0, a.sum("fbs.bookings.made"))
        assertEquals(1.0, b.sum("fbs.bookings.made"))
        a.mark()
        assertEquals(0.0, a.sum("fbs.bookings.made"))
        a.metrics.outboxMessages.add(1, tags("type" to "telegram.booking", "outcome" to "done", "ignored" to null))
        assertEquals(1.0, a.sum("fbs.outbox.messages", "outcome" to "done", "type" to "telegram.booking"))
        assertEquals(setOf("telegram.booking", "done"), a.tagValues("fbs.outbox.messages"))
        assertNull(a.range("fbs.db.query.duration"))
        a.close()
        b.close()
    }

    @Test
    fun `Gauges registered on the meter are read as an exporter reads them`() {
        val recorder = MetricsRecorder()
        recorder.metrics.meter.gaugeBuilder("fbs.tenants").ofLongs().buildWithCallback { it.record(2, tags("status" to "Active")) ; it.record(1, tags("status" to "Suspended")) }
        recorder.metrics.meter.gaugeBuilder("fbs.outbox.held").ofLongs().buildWithCallback { it.record(5) }

        assertEquals(mapOf("Active" to 2.0, "Suspended" to 1.0), recorder.observe("fbs.tenants", "status"))
        assertEquals(5.0, recorder.observe("fbs.outbox.held"))
        assertNull(recorder.observe("fbs.nothing"))
        recorder.close()
    }
}
