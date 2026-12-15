package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.IntEnum
import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
import java.time.Instant
import java.util.UUID

/**
 * Something to do once a change has been saved, such as telling people about it. It is written in the
 * same transaction as the change, so it is never lost when the change is kept, or left behind when it
 * isn't, and is done afterwards, as often as it takes.
 *
 * TiDB has no `SKIP LOCKED`, so a dispatcher takes messages by leasing them: setting
 * [lockedBy] and [lockedUntil] in a single statement. A dispatcher that dies
 * simply lets its lease run out.
 */
data class OutboxMessage(
    val id: UUID,
    val tenantId: UUID,
    /** What it is, which says what handles it, such as `telegram.booking`. */
    val type: String,
    /** JSON, whose shape depends on [type]. */
    val payload: String,
    val status: OutboxStatus = OutboxStatus.Pending,
    /** How many times it has been taken, including one that was being done when the process died. */
    val attempts: Int = 0,
    /**
     * Not before this, which is later after every failure.
     *
     * The times here keep microseconds. Whole seconds would round, so a message written just before the half
     * second would be dated a moment ahead and not be due when looked for, and messages written in the same
     * second would have no order.
     */
    val nextAttemptAt: Instant = Instant.now(),
    /** Someone has it until then, and if they haven't finished by then anyone else may take it. */
    val lockedUntil: Instant? = null,
    /** Who has it. Only they can say it is done or failed, so a dispatcher that was too slow can't undo the one that took over. */
    val lockedBy: UUID? = null,
    val createdAt: Instant = Instant.now(),
    val completedAt: Instant? = null,
    /** Why it last failed, or why it was given up on. */
    val lastError: String? = null,
)

/** Stored as its number. The C# enum has no JSON converter, so it is not written out as a name. */
enum class OutboxStatus(override val value: Int) : IntEnum {
    Pending(1),
    Done(2),

    /** Given up on. It stays so someone can see what failed, and won't be tried again. */
    Dead(3),

    /** Not done, on purpose: the organisation it was for could not be used, so nobody was told. It is kept for a while like one that is done. */
    Skipped(4),
}

object OutboxMessages : Table<OutboxMessage>("OutboxMessage") {
    val id = uuid("Id", OutboxMessage::id).primaryKey()
    val tenantId = uuid("TenantId", OutboxMessage::tenantId)
    val type = string("Type", 64, OutboxMessage::type)
    val payload = text("Payload", OutboxMessage::payload)
    val status = intEnum("Status", OutboxMessage::status)
    val attempts = int("Attempts", OutboxMessage::attempts)
    val nextAttemptAt = instant("NextAttemptAt", microseconds = true, get = OutboxMessage::nextAttemptAt)
    val lockedUntil = instantOrNull("LockedUntil", microseconds = true, get = OutboxMessage::lockedUntil)
    val lockedBy = uuidOrNull("LockedBy", OutboxMessage::lockedBy)
    val createdAt = instant("CreatedAt", microseconds = true, get = OutboxMessage::createdAt)
    val completedAt = instantOrNull("CompletedAt", microseconds = true, get = OutboxMessage::completedAt)
    val lastError = stringOrNull("LastError", 1000, OutboxMessage::lastError)

    init {
        index("IX_OutboxMessage_Status_NextAttemptAt", status, nextAttemptAt)
    }

    override fun read(row: Row) =
        OutboxMessage(
            id = row[id],
            tenantId = row[tenantId],
            type = row[type],
            payload = row[payload],
            status = row[status],
            attempts = row[attempts],
            nextAttemptAt = row[nextAttemptAt],
            lockedUntil = row[lockedUntil],
            lockedBy = row[lockedBy],
            createdAt = row[createdAt],
            completedAt = row[completedAt],
            lastError = row[lastError],
        )
}
