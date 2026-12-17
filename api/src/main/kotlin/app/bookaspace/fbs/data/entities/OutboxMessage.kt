package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.IntEnum
import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText
import app.bookaspace.fbs.data.intEnum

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

object OutboxMessages : Table("OutboxMessage") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val type = varchar("Type", 64)
    val payload = text("Payload")
    val status = intEnum<OutboxStatus>("Status")
    val attempts = integer("Attempts")
    val nextAttemptAt = instant("NextAttemptAt", fractional = true)
    val lockedUntil = instant("LockedUntil", fractional = true).nullable()
    val lockedBy = uuidText("LockedBy").nullable()
    val createdAt = instant("CreatedAt", fractional = true)
    val completedAt = instant("CompletedAt", fractional = true).nullable()
    val lastError = varchar("LastError", 1000).nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("IX_OutboxMessage_Status_NextAttemptAt", false, status, nextAttemptAt)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: OutboxMessage) {
        this[OutboxMessages.id] = e.id
        this[OutboxMessages.tenantId] = e.tenantId
        this[OutboxMessages.type] = e.type
        this[OutboxMessages.payload] = e.payload
        this[OutboxMessages.status] = e.status
        this[OutboxMessages.attempts] = e.attempts
        this[OutboxMessages.nextAttemptAt] = e.nextAttemptAt
        this[OutboxMessages.lockedUntil] = e.lockedUntil
        this[OutboxMessages.lockedBy] = e.lockedBy
        this[OutboxMessages.createdAt] = e.createdAt
        this[OutboxMessages.completedAt] = e.completedAt
        this[OutboxMessages.lastError] = e.lastError
    }

    fun insert(e: OutboxMessage) = insert { it.from(e) }
}

fun ResultRow.toOutboxMessage() =
    OutboxMessage(
        id = this[OutboxMessages.id],
        tenantId = this[OutboxMessages.tenantId],
        type = this[OutboxMessages.type],
        payload = this[OutboxMessages.payload],
        status = this[OutboxMessages.status],
        attempts = this[OutboxMessages.attempts],
        nextAttemptAt = this[OutboxMessages.nextAttemptAt],
        lockedUntil = this[OutboxMessages.lockedUntil],
        lockedBy = this[OutboxMessages.lockedBy],
        createdAt = this[OutboxMessages.createdAt],
        completedAt = this[OutboxMessages.completedAt],
        lastError = this[OutboxMessages.lastError],
    )
