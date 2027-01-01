package app.bookaspace.outbox

import app.bookaspace.data.Repositories
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.inSpan
import app.bookaspace.telemetry.poll
import app.bookaspace.telemetry.tags
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.slf4j.LoggerFactory

/**
 * Does what the outbox says needs doing: takes messages that are due, has the handler for their type do
 * them, and puts back the ones that fail, later each time, until they are given up on.
 *
 * Any number of instances can run at once, as when a new version starts while the old one is stopping.
 * They take messages with a lease (see [OutboxMessage]), so a message is handled by one at a
 * time, and a lease that has run out, because its holder died or was too slow, lets another take over.
 * If the slow one then finishes, it is too late to say anything about the message.
 *
 * @param handlers The handlers, for the types of message there are. Asked for each time messages are taken, so a handler
 * list that is made late (the application's own, `CoreServices.outboxHandlers`) is read when it is first needed.
 */
class OutboxDispatcher(
    private val repos: Repositories,
    private val handlers: () -> List<OutboxHandler>,
    private val signal: OutboxSignal,
    private val options: OutboxOptions,
    private val metrics: BookASpaceMetrics,
    private val clock: Clock = Clock.systemUTC(),
) {
    constructor(repos: Repositories, handlers: List<OutboxHandler>, signal: OutboxSignal, options: OutboxOptions, metrics: BookASpaceMetrics, clock: Clock = Clock.systemUTC()) :
        this(repos, { handlers }, signal, options, metrics, clock)

    private val repository = repos.outbox

    private val log = LoggerFactory.getLogger(OutboxDispatcher::class.java)

    private var lastPurge: Instant? = null

    /** Handles what is due, and waits for more, until the coroutine is cancelled (`ExecuteAsync`). */
    suspend fun run() {
        while (currentCoroutineContext().isActive) {
            try {
                if (processDue() == 0) {
                    signal.await(options.pollInterval)
                }
            } catch (e: CancellationException) {
                // Stopping, or else something cancelled that is not us: the same as any other failure
                currentCoroutineContext().ensureActive()
                failedAndWait(e)
            } catch (e: Exception) {
                failedAndWait(e)
            }
        }
    }

    private suspend fun failedAndWait(e: Exception) {
        // The database being unavailable, say: try again shortly instead of giving up for good
        log.error("The outbox dispatcher failed, retrying shortly", e)
        delay(options.pollInterval.toMillis())
    }

    /**
     * Handles every message that is due, and gives up on those that have used up their attempts.
     *
     * @return How many messages were handled, whether or not they worked.
     */
    suspend fun processDue(): Int {
        var handled = 0
        while (currentCoroutineContext().isActive) {
            val token = UUID.randomUUID()
            val claimed = metrics.tracer.poll("outbox.poll") {
                if (handled == 0) {
                    giveUpOnExhausted()
                    skipForInactiveTenants()
                    purge()
                }
                claim(token)
            }
            if (claimed.isEmpty()) {
                break
            }

            val byType = handlers().associateBy { it.type }
            for (message in claimed) {
                // A single batch can contain work from many requests, including other instances.
                metrics.tracer.inSpan("outbox.handle", OutboxTrace.parent(message.payload), SpanKind.CONSUMER) { span ->
                    span.setAttribute("bookaspace.outbox.type", byType[message.type]?.type ?: "unknown")
                    span.setAttribute("bookaspace.outbox.attempt", message.attempts.toLong())
                    handle(message, token, byType)
                }
                handled++
            }
        }

        return handled
    }

    private suspend fun claim(token: UUID): List<OutboxMessage> {
        val now = clock.instant()
        return repository.claim(token, now, now + options.leaseDuration, options.maxAttempts, options.batchSize, options.tenantId)
    }

    private suspend fun handle(message: OutboxMessage, token: UUID, handlers: Map<String, OutboxHandler>) {
        try {
            val handler = handlers[message.type] ?: throw OutboxPermanentFailureException("Nothing handles messages of type '${message.type}'.")

            val started = System.nanoTime()
            try {
                handler.handle(message)
            } finally {
                metrics.outboxHandleDuration.record((System.nanoTime() - started) / 1e9, tags("type" to message.type))
            }

            complete(message, token)
        } catch (e: CancellationException) {
            // Stopping. The lease will run out and it will be tried again
            currentCoroutineContext().ensureActive()
            fail(message, token, e)
        } catch (e: Exception) {
            fail(message, token, e)
        }
    }

    private suspend fun complete(message: OutboxMessage, token: UUID) {
        val updated = repository.complete(message.id, token, clock.instant())

        if (!updated) {
            log.warn("Outbox message {} ({}) was handled after its lease ran out, and has been taken by another dispatcher", message.id, message.type)
        } else {
            count(message.type, "done", 1)
        }
    }

    /** What came of a message, by its type. Handled twice, because its lease ran out, is not counted the second time. */
    private fun count(type: String, outcome: String, messages: Long) = metrics.outboxMessages.add(messages, tags("type" to type, "outcome" to outcome))

    private suspend fun fail(message: OutboxMessage, token: UUID, exception: Exception) {
        Span.current().setStatus(StatusCode.ERROR).setAttribute("error.type", exception.javaClass.name)
        val now = clock.instant()
        val error = truncate("${exception.javaClass.simpleName}: ${exception.message ?: ""}", 1000)
        val giveUp = exception is OutboxPermanentFailureException || message.attempts >= options.maxAttempts
        val nextAttemptAt = now + backoff(message.attempts)

        val updated = if (giveUp) repository.markDead(message.id, token, error) else repository.retryLater(message.id, token, nextAttemptAt, error)

        if (!updated) {
            log.warn("Outbox message {} ({}) failed after its lease ran out, and has been taken by another dispatcher", message.id, message.type, exception)
        } else if (giveUp) {
            count(message.type, "dead", 1)
            log.error("Gave up on outbox message {} ({}) after {} attempts", message.id, message.type, message.attempts, exception)
        } else {
            count(message.type, "retry", 1)
            log.warn("Outbox message {} ({}) failed on attempt {}, trying again later", message.id, message.type, message.attempts, exception)
        }
    }

    /**
     * A message that used up its attempts because its dispatcher kept dying, so nothing was left to say it
     * failed. Without this it would wait for ever.
     */
    private suspend fun giveUpOnExhausted() {
        val now = clock.instant()
        val gaveUp = repository.giveUpOnExhausted(now, options.maxAttempts, "Gave up after its dispatcher kept stopping before it finished.", options.tenantId)
        if (gaveUp > 0) {
            // Not known by type, as it is one statement
            count("unknown", "dead", gaveUp.toLong())
        }
    }

    /**
     * Messages of an organisation that can't be used, of a type that is only worth handling at the time, are given up on. The
     * rest are not claimed while it can't be (see [claim]), and wait for it.
     */
    private suspend fun skipForInactiveTenants() {
        val types = handlers().filter { it.whenTenantInactive == OutboxInactiveTenantPolicy.Skip }.map { it.type }.distinct()
        if (types.isEmpty()) {
            return
        }

        val now = clock.instant()
        for (type in types) {
            val skipped = repository.skipForInactiveTenants(type, now, "Skipped: the organisation could not be used, so nobody was told.", options.tenantId)
            if (skipped > 0) {
                count(type, "skipped", skipped.toLong())
            }
        }
    }

    private suspend fun purge() {
        val now = clock.instant()
        if (lastPurge?.let { Duration.between(it, now) < PURGE_INTERVAL } == true) {
            return
        }

        lastPurge = now
        val before = now - options.retention
        repository.purge(before, options.tenantId)
    }

    companion object {
        private val PURGE_INTERVAL = Duration.ofHours(1)

        /** 5 seconds after the first failure, then twice as long each time, up to 15 minutes. */
        internal fun backoff(attempts: Int): Duration = Duration.ofMillis((minOf(15.0 * 60, 5 * Math.pow(2.0, maxOf(0, attempts - 1).toDouble())) * 1000).toLong())

        private fun truncate(text: String, length: Int): String = if (text.length <= length) text else text.substring(0, length)
    }
}
