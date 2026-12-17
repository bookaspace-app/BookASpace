package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

/**
 * Something an admin, or the system, did to an organisation: who did what, and when. It keeps no name of a person: who did it
 * and who it was done to are kept as who they are in the organisation, and are turned into names when it is read, so that
 * when somebody's account is erased the names go from here too.
 */
data class AuditEntry(
    val id: UUID,
    val tenantId: UUID,
    /** Who did it. Nobody, if it was done by whoever runs the system. */
    val actorMemberId: UUID? = null,
    /** What was done, such as `facility.created`: the thing, and what happened to it. */
    val action: String,
    /** What it was done to, if it was one thing, such as `member`. */
    val targetType: String? = null,
    val targetId: UUID? = null,
    /** What was done, in words, without the name of a person: those are worked out from who did it and to whom. */
    val summary: String,
    val at: Instant = Instant.now(),
)

object AuditEntries : Table("AuditEntry") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val actorMemberId = uuidText("ActorMemberId").nullable()
    val action = varchar("Action", 64)
    val targetType = varchar("TargetType", 32).nullable()
    val targetId = uuidText("TargetId").nullable()
    val summary = varchar("Summary", 500)
    val at = instant("At", fractional = true)

    override val primaryKey = PrimaryKey(id)

    init {
        index("IX_AuditEntry_TenantId_At", false, tenantId, at)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: AuditEntry) {
        this[AuditEntries.id] = e.id
        this[AuditEntries.tenantId] = e.tenantId
        this[AuditEntries.actorMemberId] = e.actorMemberId
        this[AuditEntries.action] = e.action
        this[AuditEntries.targetType] = e.targetType
        this[AuditEntries.targetId] = e.targetId
        this[AuditEntries.summary] = e.summary
        this[AuditEntries.at] = e.at
    }

    fun insert(e: AuditEntry) = insert { it.from(e) }
}

fun ResultRow.toAuditEntry() =
    AuditEntry(
        id = this[AuditEntries.id],
        tenantId = this[AuditEntries.tenantId],
        actorMemberId = this[AuditEntries.actorMemberId],
        action = this[AuditEntries.action],
        targetType = this[AuditEntries.targetType],
        targetId = this[AuditEntries.targetId],
        summary = this[AuditEntries.summary],
        at = this[AuditEntries.at],
    )
