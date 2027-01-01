package app.bookaspace.telemetry

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.metrics.DoubleHistogram
import io.opentelemetry.api.metrics.LongCounter
import io.opentelemetry.api.metrics.Meter

/**
 * Counters and timers for running the service: whether it is up and fast, whether the database is keeping up,
 * whether outbound work arrives, whether people are using it, and why a sign-in was refused. OpenTelemetry exports them
 * when it is set up to, and the README says which to watch. Requests, the runtime and the HTTP clients are counted by
 * their own instrumentation.
 *
 * None of them is by organisation, so their number doesn't grow with the number of organisations. The tags have a few
 * values each, all of which are ours (a type of message, an outcome), never something a person typed.
 *
 * Made once for each application and handed to what counts: several
 * applications run in one JVM in the tests, and each has its own, which a test can read (see `MetricsRecorder` in the test
 * fixtures). [meter] is there for what registers gauges of its own.
 *
 * ```
 * val metrics = BookASpaceMetrics(openTelemetry)       // or BookASpaceMetrics.noop()
 * metrics.bookingsMade.add(3)
 * metrics.outboxMessages.add(1, tags("type" to message.type, "outcome" to "done"))
 * ```
 */
class BookASpaceMetrics private constructor(val meter: Meter, internal val openTelemetry: OpenTelemetry?) {
    constructor(meter: Meter) : this(meter, null)
    constructor(openTelemetry: OpenTelemetry) : this(openTelemetry.getMeter(METER_NAME), openTelemetry)

    internal val tracer = (openTelemetry ?: OpenTelemetry.noop()).getTracer(METER_NAME)

    // The database

    /** A transaction the database rejected and that was run again, labelled by the reason. A large increase means transactions are contending for the same rows. */
    val transactionRetries: LongCounter =
        counter("bookaspace.db.transaction.retries", "{retry}", "Transactions run again after the database turned them away")

    /** A transaction the database kept rejecting until the retries ran out. Above zero, a caller got an error. */
    val transactionsGivenUp: LongCounter =
        counter("bookaspace.db.transaction.given_up", "{transaction}", "Transactions that failed after being run again as often as they are")

    /** How long a transaction took, from taking a connection to the commit or the rollback, labelled by `outcome`: `committed` or `failed`. */
    val transactionDuration: DoubleHistogram = histogram("bookaspace.db.transaction.duration", "How long a database transaction took")

    // Bookings

    val bookingsMade: LongCounter = counter("bookaspace.bookings.made", "{booking}", "Bookings made, one for each slot")

    val bookingsChanged: LongCounter = counter("bookaspace.bookings.changed", "{booking}", "Bookings changed")

    val bookingsCancelled: LongCounter = counter("bookaspace.bookings.cancelled", "{booking}", "Bookings cancelled")

    /** Requests to book or move something that were refused because somebody else has it. */
    val bookingClashes: LongCounter = counter("bookaspace.bookings.clashes", "{request}", "Requests refused because the time is taken")

    /** An organisation past a limit on what it can hold or create, labelled by which limit. */
    val quotaRefusals: LongCounter = counter("bookaspace.quota.refusals", "{request}", "Requests refused because the organisation is at a limit")

    // Outbound

    /** How the outbox handled a message, by type and outcome: `done`, `retry`, `dead` or `skipped`. */
    val outboxMessages: LongCounter = counter("bookaspace.outbox.messages", "{message}", "Outbox messages handled, by type and outcome")

    val outboxHandleDuration: DoubleHistogram = histogram("bookaspace.outbox.handle.duration", "How long an outbox message took to handle")

    /** Telegram messages, one for each person: `sent`, `blocked` (they stopped the bot, or the chat is gone) or `failed`. */
    val telegramMessages: LongCounter = counter("bookaspace.telegram.messages", "{message}", "Telegram messages, one for each person, by result")

    val telegramSendDuration: DoubleHistogram = histogram("bookaspace.telegram.send.duration", "How long Telegram took to take a message")

    /** An organisation's calendar that was refused by Google and so stopped being sent to, until somebody puts it right. */
    val calendarsFailed: LongCounter =
        counter("bookaspace.calendar.connections.failed", "{connection}", "Calendars that Google refused, and were stopped")

    // Sign-in

    /** Session tokens that were refused, by reason: `expired`, `signature`, `unknown_key`, `issuer`, `azp`, `subject` or `invalid`. */
    val authFailures: LongCounter = counter("bookaspace.auth.failures", "{token}", "Session tokens refused, by why")

    /** Webhooks from Clerk, by type and result: `accepted`, `invalid_signature` or `not_configured`. */
    val webhooks: LongCounter = counter("bookaspace.webhooks.received", "{webhook}", "Webhooks received, by type and result")

    val rateLimitRejections: LongCounter =
        counter("bookaspace.rate_limit.rejections", "{request}", "Requests refused for being too many, by which limit")

    // Usage

    val tenantsCreated: LongCounter = counter("bookaspace.tenants.created", "{tenant}", "Organisations made")

    val accountsCreated: LongCounter = counter("bookaspace.accounts.created", "{account}", "Accounts made the first time somebody signed in")

    val accountsErased: LongCounter = counter("bookaspace.accounts.erased", "{account}", "Accounts erased because Clerk said they were deleted")

    /**
     * Joining with a link, by outcome: `joined`, `waiting` (for an admin), `already_in`, `full` (the
     * organisation is at its limit of people), `unusable` (ended, revoked or used up) or `not_found` (no such link; many of these are guessed).
     */
    val invitesUsed: LongCounter = counter("bookaspace.invites.used", "{use}", "Invite links used, by outcome")

    val placesClaimed: LongCounter =
        counter("bookaspace.claims.completed", "{claim}", "People carried over from before who took over their place")

    val telegramLinked: LongCounter = counter("bookaspace.telegram.linked", "{link}", "Telegram chats connected to an account")

    private fun counter(name: String, unit: String, description: String): LongCounter =
        meter.counterBuilder(name).setUnit(unit).setDescription(description).build()

    private fun histogram(name: String, description: String): DoubleHistogram =
        meter.histogramBuilder(name).setUnit("s").setDescription(description).setExplicitBucketBoundariesAdvice(SECONDS_BUCKETS).build()

    companion object {
        const val METER_NAME = "BookASpace"

        /** Fast things (a statement, a send) are in milliseconds, and slow ones (Telegram, Google) in seconds. */
        private val SECONDS_BUCKETS = listOf(0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 30.0)

        /** Metrics that go nowhere, for what is run without any being read. */
        fun noop(): BookASpaceMetrics = BookASpaceMetrics(OpenTelemetry.noop().getMeter(METER_NAME))

        /** The tags of a measurement, with a null value left out. */
        fun tags(vararg tags: Pair<String, String?>): Attributes {
            val builder = Attributes.builder()
            for ((key, value) in tags) {
                if (value != null) builder.put(AttributeKey.stringKey(key), value)
            }
            return builder.build()
        }
    }
}

/** Shorthand for [BookASpaceMetrics.tags]. */
fun tags(vararg tags: Pair<String, String?>): Attributes = BookASpaceMetrics.tags(*tags)
