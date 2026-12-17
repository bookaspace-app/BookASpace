package app.bookaspace.outbox

import app.bookaspace.data.Database
import app.bookaspace.data.entities.OutboxMessage
import app.bookaspace.data.legacy.OutboxMessages
import app.bookaspace.data.entities.OutboxStatus
import app.bookaspace.data.entities.TenantStatus
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.tags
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
 * @param handlers The handlers, of every slice, for the types of message there are. Asked for each time messages are taken, so a handler
 * list that is made late (the application's own, `CoreServices.outboxHandlers`) is read when it is first needed.
 */
class OutboxDispatcher(
    private val db: Database,
    private val handlers: () -> List<OutboxHandler>,
    private val signal: OutboxSignal,
    private val options: OutboxOptions,
    private val metrics: BookASpaceMetrics,
    private val clock: Clock = Clock.systemUTC(),
) {
    constructor(db: Database, handlers: List<OutboxHandler>, signal: OutboxSignal, options: OutboxOptions, metrics: BookASpaceMetrics, clock: Clock = Clock.systemUTC()) :
        this(db, { handlers }, signal, options, metrics, clock)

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
        giveUpOnExhausted()
        skipForInactiveTenants()
        purge()

        var handled = 0
        while (currentCoroutineContext().isActive) {
            val token = UUID.randomUUID()
            val claimed = claim(token)
            if (claimed.isEmpty()) {
                break
            }

            val byType = handlers().associateBy { it.type }
            for (message in claimed) {
                handle(message, token, byType)
                handled++
            }
        }

        return handled
    }

    /**
     * Leases the messages that are due to whoever asks first. It is one statement, so two dispatchers
     * asking together get different messages: whichever is second waits for the first and then looks again.
     */
    private suspend fun claim(token: UUID): List<OutboxMessage> {
        val now = clock.instant()
        val tenantId = options.tenantId
        val parameters =
            mutableMapOf<String, Any?>(
                "token" to token,
                "until" to now + options.leaseDuration,
                "pending" to OutboxStatus.Pending,
                "now" to now,
                "maxAttempts" to options.maxAttempts,
                "limit" to options.batchSize,
                "active" to TenantStatus.Active,
            )
        if (tenantId != null) {
            parameters["tenantId"] = tenantId
        }

        val claimed =
            db.execute(
                """
                UPDATE OutboxMessage
                SET LockedBy = :token, LockedUntil = :until, Attempts = Attempts + 1
                WHERE Status = :pending
                  AND NextAttemptAt <= :now
                  AND (LockedUntil IS NULL OR LockedUntil < :now)
                  AND Attempts < :maxAttempts
                  AND NOT EXISTS (SELECT 1 FROM Tenant WHERE Tenant.Id = OutboxMessage.TenantId AND Tenant.Status <> :active)
                  ${if (tenantId == null) "" else "AND TenantId = :tenantId"}
                ORDER BY NextAttemptAt, CreatedAt
                LIMIT :limit
                """.trimIndent(),
                parameters,
            )

        if (claimed == 0) {
            return emptyList()
        }

        return db.select(OutboxMessages, "WHERE LockedBy = ? AND Status = ? ORDER BY NextAttemptAt, CreatedAt", token, OutboxStatus.Pending)
    }

    private suspend fun handle(message: OutboxMessage, token: UUID, handlers: Map<String, OutboxHandler>) {
        try {
            val handler = handlers[message.type] ?: throw OutboxPermanentFailureException("Nothing handles messages of type '${message.type}'.")

            val started = System.nanoTime()
            try {
                handler.handle(
                    app.bookaspace.outbox.OutboxMessage(message.id, message.tenantId, message.type, kotlinx.serialization.json.Json.parseToJsonElement(message.payload)),
                )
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
        val updated =
            db.execute(
                "UPDATE OutboxMessage SET Status = ?, CompletedAt = ?, LockedBy = NULL, LockedUntil = NULL, LastError = NULL WHERE Id = ? AND LockedBy = ?",
                OutboxStatus.Done,
                clock.instant(),
                message.id,
                token,
            )

        if (updated == 0) {
            log.warn("Outbox message {} ({}) was handled after its lease ran out, and has been taken by another dispatcher", message.id, message.type)
        } else {
            count(message.type, "done", 1)
        }
    }

    /** What came of a message, by its type. Handled twice, because its lease ran out, is not counted the second time. */
    private fun count(type: String, outcome: String, messages: Long) = metrics.outboxMessages.add(messages, tags("type" to type, "outcome" to outcome))

    private suspend fun fail(message: OutboxMessage, token: UUID, exception: Exception) {
        val now = clock.instant()
        val error = truncate("${exception.javaClass.simpleName}: ${exception.message ?: ""}", 1000)
        val giveUp = exception is OutboxPermanentFailureException || message.attempts >= options.maxAttempts
        val nextAttemptAt = now + backoff(message.attempts)

        val updated =
            if (giveUp) {
                db.execute(
                    "UPDATE OutboxMessage SET Status = ?, LockedBy = NULL, LockedUntil = NULL, LastError = ? WHERE Id = ? AND LockedBy = ?",
                    OutboxStatus.Dead,
                    error,
                    message.id,
                    token,
                )
            } else {
                db.execute(
                    "UPDATE OutboxMessage SET NextAttemptAt = ?, LockedBy = NULL, LockedUntil = NULL, LastError = ? WHERE Id = ? AND LockedBy = ?",
                    nextAttemptAt,
                    error,
                    message.id,
                    token,
                )
            }

        if (updated == 0) {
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
        val tenantId = options.tenantId
        val gaveUp =
            db.execute(
                """
                UPDATE OutboxMessage
                SET Status = ?, LockedBy = NULL, LockedUntil = NULL, LastError = ?
                WHERE Status = ? AND Attempts >= ? AND (LockedUntil IS NULL OR LockedUntil < ?)
                ${if (tenantId == null) "" else "AND TenantId = ?"}
                """.trimIndent(),
                *listOfNotNull<Any>(
                    OutboxStatus.Dead,
                    "Gave up after its dispatcher kept stopping before it finished.",
                    OutboxStatus.Pending,
                    options.maxAttempts,
                    now,
                    tenantId,
                ).toTypedArray(),
            )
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
        val tenantId = options.tenantId
        for (type in types) {
            val skipped =
                db.execute(
                    """
                    UPDATE OutboxMessage
                    SET Status = ?, CompletedAt = ?, LockedBy = NULL, LockedUntil = NULL, LastError = ?
                    WHERE Status = ?
                      AND (LockedUntil IS NULL OR LockedUntil < ?)
                      AND Type = ?
                      AND EXISTS (SELECT 1 FROM Tenant WHERE Tenant.Id = OutboxMessage.TenantId AND Tenant.Status <> ?)
                      ${if (tenantId == null) "" else "AND TenantId = ?"}
                    """.trimIndent(),
                    *listOfNotNull<Any>(
                        OutboxStatus.Skipped,
                        now,
                        "Skipped: the organisation could not be used, so nobody was told.",
                        OutboxStatus.Pending,
                        now,
                        type,
                        TenantStatus.Active,
                        tenantId,
                    ).toTypedArray(),
                )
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
        val tenantId = options.tenantId
        db.execute(
            "DELETE FROM OutboxMessage WHERE (Status = ? OR Status = ?) AND CompletedAt < ? ${if (tenantId == null) "" else "AND TenantId = ?"}",
            *listOfNotNull<Any>(OutboxStatus.Done, OutboxStatus.Skipped, before, tenantId).toTypedArray(),
        )
    }

    companion object {
        private val PURGE_INTERVAL = Duration.ofHours(1)

        /** 5 seconds after the first failure, then twice as long each time, up to 15 minutes. */
        internal fun backoff(attempts: Int): Duration = Duration.ofMillis((minOf(15.0 * 60, 5 * Math.pow(2.0, maxOf(0, attempts - 1).toDouble())) * 1000).toLong())

        private fun truncate(text: String, length: Int): String = if (text.length <= length) text else text.substring(0, length)
    }
}
