package app.bookaspace.outbox

import app.bookaspace.data.Database
import app.bookaspace.data.insertAll
import app.bookaspace.data.saveWhere
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.tenants.Tenants
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.min
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.json.json

/**
 * Something to do once a change has been saved, such as telling people about it. It is written in the same transaction as the change, so it is never
 * lost when the change is kept, or left behind when it isn't, and is done afterwards, as often as it takes. The `outbox_messages` table.
 *
 * TiDB has no `SKIP LOCKED`, so a dispatcher takes messages by leasing them: setting `locked_by` and `locked_until` in a single statement. A dispatcher
 * that dies simply lets its lease run out.
 */
object OutboxMessages : UUIDTable("outbox_messages") {
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)

    /** What it is, which says what handles it, such as `telegram.booking`. */
    val type = varchar("type", 64)

    /** Its shape depends on [type]. */
    val payload = json<JsonElement>("payload", Json, JsonElement.serializer())
    val status = enumerationByName<OutboxStatus>("status", 16)
    val attempts = integer("attempts").default(0)
    val nextAttemptAt = timestamp("next_attempt_at")
    val lockedUntil = timestamp("locked_until").nullable()
    val lockedBy = javaUUID("locked_by").nullable()
    val createdAt = timestamp("created_at")
    val completedAt = timestamp("completed_at").nullable()
    val lastError = varchar("last_error", 1000).nullable()

    init {
        index("ix_outbox_messages_status_next_attempt", false, status, nextAttemptAt)
    }
}

@Serializable
enum class OutboxStatus {
    Pending,
    Done,

    /** Given up on. It stays so someone can see what failed, and won't be tried again. */
    Dead,

    /** Not done, on purpose: the organisation it was for could not be used, so nobody was told. Kept for a while like one that is done. */
    Skipped,
}

data class OutboxMessage(
    val id: UUID,
    val tenantId: UUID,
    val type: String,
    val payload: JsonElement,
    val status: OutboxStatus = OutboxStatus.Pending,
    /** How many times it has been taken, including one that was being done when the process died. */
    val attempts: Int = 0,
    /** Not before this, which is later after every failure. Kept to the microsecond so messages written in the same second have an order. */
    val nextAttemptAt: Instant = Instant.now(),
    val lockedUntil: Instant? = null,
    /** Who has it. Only they can say it is done or failed, so a dispatcher that was too slow can't undo the one that took over. */
    val lockedBy: UUID? = null,
    val createdAt: Instant = Instant.now(),
    val completedAt: Instant? = null,
    val lastError: String? = null,
) {
    /** The payload as JSON text. */
    val payloadText: String get() = payload.toString()
}

/** How many messages of a type, and when the oldest was due (null when that is not asked). */
class TypeBacklog(val type: String, val count: Long, val oldest: Instant?)

class OutboxRepository(private val db: Database) {
    suspend fun add(message: OutboxMessage) {
        db.transaction { OutboxMessages.insert { it.write(message) } }
    }

    suspend fun save(message: OutboxMessage) {
        db.transaction { OutboxMessages.saveWhere({ OutboxMessages.id eq message.id }) { it.write(message) } }
    }

    suspend fun find(id: UUID): OutboxMessage? = db.transaction { OutboxMessages.selectAll().where { OutboxMessages.id eq id }.firstOrNull()?.toMessage() }

    suspend fun findAll(ids: Collection<UUID>): List<OutboxMessage> =
        db.transaction { if (ids.isEmpty()) emptyList() else OutboxMessages.selectAll().where { OutboxMessages.id inList ids }.map { it.toMessage() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertAll(messages: List<OutboxMessage>) {
        db.transaction { OutboxMessages.insertAll(messages) { write(it) } }
    }

    suspend fun forTenant(tenantId: UUID): List<OutboxMessage> =
        db.transaction { OutboxMessages.selectAll().where { OutboxMessages.tenantId eq tenantId }.orderBy(OutboxMessages.createdAt).map { it.toMessage() } }

    /**
     * Leases the messages that are due to [token]. They are read with a lock, so a dispatcher asking together waits for this one and then finds them taken:
     * two never get the same message. Messages of organisations that are not active wait.
     */
    suspend fun claim(token: UUID, now: Instant, until: Instant, maxAttempts: Int, limit: Int, tenantId: UUID? = null): List<OutboxMessage> =
        db.transaction {
            val active = Tenants.select(Tenants.id).where { Tenants.status eq TenantStatus.Active }
            val due = (OutboxMessages.status eq OutboxStatus.Pending) and (OutboxMessages.nextAttemptAt lessEq now) and
                (OutboxMessages.lockedUntil.isNull() or (OutboxMessages.lockedUntil less now)) and (OutboxMessages.attempts less maxAttempts) and
                (OutboxMessages.tenantId inSubQuery active)
            val messages =
                OutboxMessages.selectAll()
                    .where { if (tenantId == null) due else due and (OutboxMessages.tenantId eq tenantId) }
                    .orderBy(OutboxMessages.nextAttemptAt to SortOrder.ASC, OutboxMessages.createdAt to SortOrder.ASC)
                    .limit(limit)
                    .forUpdate()
                    .map { it.toMessage() }
            if (messages.isNotEmpty()) {
                OutboxMessages.update({ OutboxMessages.id inList messages.map { it.id } }) {
                    it[lockedBy] = token
                    it[lockedUntil] = until
                    it[attempts] = attempts + 1
                }
            }
            messages.map { it.copy(lockedBy = token, lockedUntil = until, attempts = it.attempts + 1) }
        }

    /** Replaces what the message holds, such as who has been told already, so trying again picks up from there. */
    suspend fun updatePayload(id: UUID, payload: JsonElement) {
        db.transaction { OutboxMessages.update({ OutboxMessages.id eq id }) { it[OutboxMessages.payload] = payload } }
    }

    /** Marks it done, if it is still leased to [token]. False if another dispatcher has taken it. */
    suspend fun complete(id: UUID, token: UUID, at: Instant): Boolean =
        db.transaction {
            OutboxMessages.update({ (OutboxMessages.id eq id) and (OutboxMessages.lockedBy eq token) }) {
                it[status] = OutboxStatus.Done
                it[completedAt] = at
                it[lockedBy] = null
                it[lockedUntil] = null
                it[lastError] = null
            } > 0
        }

    /** Releases it to be tried again at [nextAttemptAt]. False if another dispatcher has taken it. */
    suspend fun retryLater(id: UUID, token: UUID, nextAttemptAt: Instant, error: String): Boolean =
        db.transaction {
            OutboxMessages.update({ (OutboxMessages.id eq id) and (OutboxMessages.lockedBy eq token) }) {
                it[OutboxMessages.nextAttemptAt] = nextAttemptAt
                it[lockedBy] = null
                it[lockedUntil] = null
                it[lastError] = error
            } > 0
        }

    /** Gives up on it, if it is still leased to [token]. */
    suspend fun markDead(id: UUID, token: UUID, error: String): Boolean =
        db.transaction {
            OutboxMessages.update({ (OutboxMessages.id eq id) and (OutboxMessages.lockedBy eq token) }) {
                it[status] = OutboxStatus.Dead
                it[lockedBy] = null
                it[lockedUntil] = null
                it[lastError] = error
            } > 0
        }

    /** Gives up on messages that used up their attempts because their dispatcher kept dying. Returns how many. */
    suspend fun giveUpOnExhausted(now: Instant, maxAttempts: Int, error: String, tenantId: UUID? = null): Int =
        db.transaction {
            val where = (OutboxMessages.status eq OutboxStatus.Pending) and (OutboxMessages.attempts greaterEq maxAttempts) and
                (OutboxMessages.lockedUntil.isNull() or (OutboxMessages.lockedUntil less now))
            OutboxMessages.update({ if (tenantId == null) where else where and (OutboxMessages.tenantId eq tenantId) }) {
                it[status] = OutboxStatus.Dead
                it[lockedBy] = null
                it[lockedUntil] = null
                it[lastError] = error
            }
        }

    /** Skips pending messages of [type] whose organisation is not active. Returns how many. */
    suspend fun skipForInactiveTenants(type: String, now: Instant, error: String, tenantId: UUID? = null): Int =
        db.transaction {
            val inactive = Tenants.select(Tenants.id).where { Tenants.status neq TenantStatus.Active }
            val where = (OutboxMessages.status eq OutboxStatus.Pending) and (OutboxMessages.type eq type) and
                (OutboxMessages.lockedUntil.isNull() or (OutboxMessages.lockedUntil less now)) and (OutboxMessages.tenantId inSubQuery inactive)
            OutboxMessages.update({ if (tenantId == null) where else where and (OutboxMessages.tenantId eq tenantId) }) {
                it[status] = OutboxStatus.Skipped
                it[completedAt] = now
                it[lockedBy] = null
                it[lockedUntil] = null
                it[lastError] = error
            }
        }

    /** Deletes messages that were done or skipped before [before]. */
    suspend fun purge(before: Instant, tenantId: UUID? = null): Int =
        db.transaction {
            val where = (OutboxMessages.status inList listOf(OutboxStatus.Done, OutboxStatus.Skipped)) and (OutboxMessages.completedAt less before)
            OutboxMessages.deleteWhere { if (tenantId == null) where else where and (OutboxMessages.tenantId eq tenantId) }
        }

    /** What is waiting and due, by type: how many, and since when the oldest. Messages held back by an organisation that is not active are not counted. */
    suspend fun dueByType(now: Instant): List<TypeBacklog> =
        db.transaction {
            val count = OutboxMessages.id.count()
            val oldest = OutboxMessages.nextAttemptAt.min()
            OutboxMessages.join(Tenants, JoinType.INNER, OutboxMessages.tenantId, Tenants.id)
                .select(OutboxMessages.type, count, oldest)
                .where { (OutboxMessages.status eq OutboxStatus.Pending) and (OutboxMessages.nextAttemptAt lessEq now) and (Tenants.status eq TenantStatus.Active) }
                .groupBy(OutboxMessages.type)
                .map { TypeBacklog(it[OutboxMessages.type], it[count], it[oldest]) }
        }

    suspend fun deadByType(): List<TypeBacklog> =
        db.transaction {
            val count = OutboxMessages.id.count()
            OutboxMessages.select(OutboxMessages.type, count).where { OutboxMessages.status eq OutboxStatus.Dead }.groupBy(OutboxMessages.type)
                .map { TypeBacklog(it[OutboxMessages.type], it[count], null) }
        }

    /** Pending messages that wait because their organisation is not active. */
    suspend fun heldCount(): Long =
        db.transaction {
            OutboxMessages.join(Tenants, JoinType.INNER, OutboxMessages.tenantId, Tenants.id)
                .select(OutboxMessages.id.count())
                .where { (OutboxMessages.status eq OutboxStatus.Pending) and (Tenants.status neq TenantStatus.Active) }
                .single()[OutboxMessages.id.count()]
        }

    private fun UpdateBuilder<*>.write(m: OutboxMessage) {
        this[OutboxMessages.id] = m.id
        this[OutboxMessages.tenantId] = m.tenantId
        this[OutboxMessages.type] = m.type
        this[OutboxMessages.payload] = m.payload
        this[OutboxMessages.status] = m.status
        this[OutboxMessages.attempts] = m.attempts
        this[OutboxMessages.nextAttemptAt] = m.nextAttemptAt
        this[OutboxMessages.lockedUntil] = m.lockedUntil
        this[OutboxMessages.lockedBy] = m.lockedBy
        this[OutboxMessages.createdAt] = m.createdAt
        this[OutboxMessages.completedAt] = m.completedAt
        this[OutboxMessages.lastError] = m.lastError
    }

    private fun ResultRow.toMessage() =
        OutboxMessage(
            this[OutboxMessages.id].value, this[OutboxMessages.tenantId].value, this[OutboxMessages.type], this[OutboxMessages.payload], this[OutboxMessages.status],
            this[OutboxMessages.attempts], this[OutboxMessages.nextAttemptAt], this[OutboxMessages.lockedUntil], this[OutboxMessages.lockedBy], this[OutboxMessages.createdAt],
            this[OutboxMessages.completedAt], this[OutboxMessages.lastError],
        )
}
