package app.bookaspace.fbs.outbox

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.json.Payloads
import java.time.Clock
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

/**
 * Does the work for one type of outbox message. A slice offers its handlers from `Slice.outboxHandlers()`. [handle] still takes the old message class until the Outbox
 * slice moves it to [OutboxMessage].
 */
interface OutboxHandler {
    /** The [OutboxMessage.type] it handles. */
    val type: String

    /**
     * Does it. It can be called more than once for the same message, when it failed part way or its
     * dispatcher died, so it has to be safe to repeat, or to pick up where it left off. Throwing means
     * try again later.
     */
    suspend fun handle(message: app.bookaspace.fbs.data.entities.OutboxMessage)

    /**
     * What is done with a message of an organisation that isn't active, which is one that has been suspended, or is to be deleted:
     * nothing is sent for it, to anywhere. By default it waits, and is handled if the organisation is made active again, which is
     * right for what puts something in step (a calendar). Something that is only worth doing at the time, such as telling people,
     * is skipped.
     */
    val whenTenantInactive: OutboxInactiveTenantPolicy get() = OutboxInactiveTenantPolicy.Hold
}

enum class OutboxInactiveTenantPolicy {
    /** It waits, without being tried, until the organisation is active. */
    Hold,

    /** It is given up on, without being tried, and marked as skipped. */
    Skip,
}

/** Thrown by a handler when trying again can't help, such as a message that makes no sense. */
class OutboxPermanentFailureException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The `Outbox` section of the configuration.
 *
 * @property pollInterval How long to wait for something new before looking anyway, for messages written by another instance.
 * @property leaseDuration How long a message is held while it is handled. A handler that takes longer than this may have it done twice.
 * @property batchSize How many messages are taken at a time.
 * @property maxAttempts How many times a message is tried before it is given up on.
 * @property retention How long messages that are done are kept.
 * @property tenantId Only handle this tenant's messages. Unset, it handles everyone's.
 */
class OutboxOptions(
    val pollInterval: Duration = Duration.ofSeconds(10),
    val leaseDuration: Duration = Duration.ofMinutes(2),
    val batchSize: Int = 20,
    val maxAttempts: Int = 8,
    val retention: Duration = Duration.ofDays(7),
    val tenantId: UUID? = null,
) {
    companion object {
        fun from(config: Configuration): OutboxOptions {
            val s = config.section("Outbox")
            val d = OutboxOptions()
            return OutboxOptions(
                s.getDuration("PollInterval", d.pollInterval),
                s.getDuration("LeaseDuration", d.leaseDuration),
                s.getInt("BatchSize", d.batchSize),
                s.getInt("MaxAttempts", d.maxAttempts),
                s.getDuration("Retention", d.retention),
                s["TenantId"]?.takeIf { it.isNotBlank() }?.let { UUID.fromString(it) },
            )
        }
    }
}

/**
 * Wakes the dispatcher when there is something new, so a message doesn't wait for the next poll.
 * Nothing depends on it: the dispatcher polls anyway, and another instance may have written the message.
 */
class OutboxSignal {
    private val channel = Channel<Boolean>(1, BufferOverflow.DROP_LATEST)

    /** (`Notify`) */
    fun notifyNew() {
        channel.trySend(true)
    }

    /** Waits until [notifyNew] is called, or the time is up. */
    suspend fun await(timeout: Duration) {
        withTimeoutOrNull(timeout.toMillis().coerceAtLeast(0)) { channel.receive() }
    }
}

/** Puts messages in the outbox. */
class OutboxWriter(db: Database, private val clock: Clock = Clock.systemUTC()) {
    private val repository = OutboxRepository(db)

    /**
     * Adds a message to be handled once the transaction it is called in commits. Call [OutboxSignal.notifyNew] after that so it is
     * handled straight away, or the dispatcher finds it on its next poll. The payload is written as the outbox's JSON is
     * ([Payloads]: the property names as they are in C#).
     *
     * @return The message's ID.
     */
    suspend inline fun <reified T> enqueue(tenantId: UUID, type: String, payload: T): UUID = enqueue(tenantId, type, serializer<T>(), payload)

    suspend fun <T> enqueue(tenantId: UUID, type: String, serializer: KSerializer<T>, payload: T): UUID = enqueueJson(tenantId, type, Payloads.encode(serializer, payload))

    /** A message whose payload is JSON already. */
    suspend fun enqueueJson(tenantId: UUID, type: String, payload: String): UUID {
        val now = clock.instant()
        val id = UUID.randomUUID()
        repository.add(OutboxMessage(id = id, tenantId = tenantId, type = type, payload = Json.parseToJsonElement(payload), nextAttemptAt = now, createdAt = now))
        return id
    }
}
