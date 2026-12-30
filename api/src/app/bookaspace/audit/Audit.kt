package app.bookaspace.audit

import app.bookaspace.data.Database
import app.bookaspace.data.insertAll
import app.bookaspace.data.saveWhere
import app.bookaspace.tenants.Tenants
import app.bookaspace.members.Members
import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll

/** The history of what was done in an organisation. The `audit_entries` table. */
object AuditEntries : UUIDTable("audit_entries") {
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)

    /** Who did it. Nobody, if it was done by whoever runs the system, or they are gone. */
    val actorMemberId = optReference("actor_member_id", Members, onDelete = ReferenceOption.SET_NULL)
    val action = varchar("action", 64)
    val targetType = varchar("target_type", 32).nullable()

    /** What it was done to: it points at different tables, so it is not a foreign key. */
    val targetId = javaUUID("target_id").nullable()
    val summary = varchar("summary", 500)
    val occurredAt = timestamp("occurred_at")

    init {
        index("ix_audit_entries_tenant_occurred", false, tenantId, occurredAt)
    }
}

/** One thing that was done: its [action] such as `facility.created`, and what it was done to. */
data class AuditEntry(
    val id: UUID,
    val tenantId: UUID,
    val actorMemberId: UUID?,
    val action: String,
    val targetType: String?,
    val targetId: UUID?,
    /** What was done, in words, without the name of a person: those are worked out from who did it and to whom. */
    val summary: String,
    val occurredAt: Instant = Instant.now(),
)

class AuditRepository(private val db: Database) {
    suspend fun add(entry: AuditEntry) {
        db.transaction { AuditEntries.insert { it.write(entry) } }
    }

    suspend fun save(entry: AuditEntry) {
        db.transaction { AuditEntries.saveWhere({ AuditEntries.id eq entry.id }) { it.write(entry) } }
    }

    suspend fun find(id: UUID): AuditEntry? = db.transaction { AuditEntries.selectAll().where { AuditEntries.id eq id }.firstOrNull()?.toAuditEntry() }

    suspend fun findAll(ids: Collection<UUID>): List<AuditEntry> =
        db.transaction { if (ids.isEmpty()) emptyList() else AuditEntries.selectAll().where { AuditEntries.id inList ids }.map { it.toAuditEntry() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertAll(entries: List<AuditEntry>) {
        db.transaction { AuditEntries.insertAll(entries) { write(it) } }
    }

    /** The newest first, those before [before] if it is given. */
    suspend fun recent(tenantId: UUID, limit: Int, before: Instant? = null): List<AuditEntry> =
        db.transaction {
            val query = AuditEntries.selectAll().where { (AuditEntries.tenantId eq tenantId) and (before?.let { AuditEntries.occurredAt less it } ?: org.jetbrains.exposed.v1.core.Op.TRUE) }
            query.orderBy(AuditEntries.occurredAt, SortOrder.DESC).limit(limit).map { it.toAuditEntry() }
        }

    /** All of the organisation's, the oldest first. */
    suspend fun ofTenant(tenantId: UUID): List<AuditEntry> =
        db.transaction { AuditEntries.selectAll().where { AuditEntries.tenantId eq tenantId }.orderBy(AuditEntries.occurredAt).map { it.toAuditEntry() } }

    private fun UpdateBuilder<*>.write(e: AuditEntry) {
        this[AuditEntries.id] = e.id
        this[AuditEntries.tenantId] = e.tenantId
        this[AuditEntries.actorMemberId] = e.actorMemberId
        this[AuditEntries.action] = e.action
        this[AuditEntries.targetType] = e.targetType
        this[AuditEntries.targetId] = e.targetId
        this[AuditEntries.summary] = e.summary
        this[AuditEntries.occurredAt] = e.occurredAt
    }

    private fun ResultRow.toAuditEntry() =
        AuditEntry(
            this[AuditEntries.id].value, this[AuditEntries.tenantId].value, this[AuditEntries.actorMemberId]?.value, this[AuditEntries.action], this[AuditEntries.targetType],
            this[AuditEntries.targetId], this[AuditEntries.summary], this[AuditEntries.occurredAt],
        )
}
