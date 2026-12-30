@file:UseSerializers(IsoDuration::class, UuidSerializer::class)

package app.bookaspace.outbox

import app.bookaspace.data.Repositories
import app.bookaspace.config.IsoDuration
import app.bookaspace.json.AppJson
import app.bookaspace.json.UuidSerializer
import java.time.Clock
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.serializer

/**
 * Does the work for one type of outbox message. The dispatcher is given them by `CoreServices.outboxHandlers`.
 */
interface OutboxHandler {
    /** The [OutboxMessage.type] it handles. */
    val type: String

    /**
     * Does it. It can be called more than once for the same message, when it failed part way or its
     * dispatcher died, so it has to be safe to repeat, or to pick up where it left off. Throwing means
     * try again later.
     */
    suspend fun handle(message: OutboxMessage)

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
 * The `outbox` section of the settings.
 *
 * @property pollInterval How long to wait for something new before looking anyway, for messages written by another instance.
 * @property leaseDuration How long a message is held while it is handled. A handler that takes longer than this may have it done twice.
 * @property batchSize How many messages are taken at a time.
 * @property maxAttempts How many times a message is tried before it is given up on.
 * @property retention How long messages that are done are kept.
 * @property tenantId Only handle this tenant's messages. Unset, it handles everyone's.
 */
@Serializable
class OutboxOptions(
    val pollInterval: Duration = Duration.ofSeconds(10),
    val leaseDuration: Duration = Duration.ofMinutes(2),
    val batchSize: Int = 20,
    val maxAttempts: Int = 8,
    val retention: Duration = Duration.ofDays(7),
    val tenantId: UUID? = null,
)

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
class OutboxWriter(repos: Repositories, private val clock: Clock = Clock.systemUTC()) {
    private val repository = repos.outbox

    /**
     * Adds a message to be handled once the transaction it is called in commits. Call [OutboxSignal.notifyNew] after that so it is
     * handled straight away, or the dispatcher finds it on its next poll. The payload is written as JSON with [AppJson].
     *
     * @return The message's ID.
     */
    suspend inline fun <reified T> enqueue(tenantId: UUID, type: String, payload: T): UUID = enqueue(tenantId, type, serializer<T>(), payload)

    suspend fun <T> enqueue(tenantId: UUID, type: String, serializer: KSerializer<T>, payload: T): UUID {
        val message = message(tenantId, type, serializer, payload)
        repository.add(message)
        return message.id
    }

    /** Adds a message for each of [payloads], in one round trip. */
    suspend inline fun <reified T> enqueueAll(tenantId: UUID, type: String, payloads: List<T>) = enqueueAll(tenantId, type, serializer<T>(), payloads)

    suspend fun <T> enqueueAll(tenantId: UUID, type: String, serializer: KSerializer<T>, payloads: List<T>) {
        payloads.chunked(500).forEach { chunk -> repository.insertAll(chunk.map { message(tenantId, type, serializer, it) }) }
    }

    private fun <T> message(tenantId: UUID, type: String, serializer: KSerializer<T>, payload: T): OutboxMessage {
        val now = clock.instant()
        return OutboxMessage(
            id = UUID.randomUUID(), tenantId = tenantId, type = type, payload = AppJson.encodeToJsonElement(serializer, payload), nextAttemptAt = now, createdAt = now,
        )
    }
}
