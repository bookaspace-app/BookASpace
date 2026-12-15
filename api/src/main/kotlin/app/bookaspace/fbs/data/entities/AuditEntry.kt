package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
import java.time.Instant
import java.util.UUID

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

object AuditEntries : Table<AuditEntry>("AuditEntry") {
    val id = uuid("Id", AuditEntry::id).primaryKey()
    val tenantId = uuid("TenantId", AuditEntry::tenantId)
    val actorMemberId = uuidOrNull("ActorMemberId", AuditEntry::actorMemberId)
    val action = string("Action", 64, AuditEntry::action)
    val targetType = stringOrNull("TargetType", 32, AuditEntry::targetType)
    val targetId = uuidOrNull("TargetId", AuditEntry::targetId)
    val summary = string("Summary", 500, AuditEntry::summary)
    val at = instant("At", microseconds = true, AuditEntry::at)

    init {
        index("IX_AuditEntry_TenantId_At", tenantId.asc(), at.desc())
    }

    override fun read(row: Row) =
        AuditEntry(
            id = row[id],
            tenantId = row[tenantId],
            actorMemberId = row[actorMemberId],
            action = row[action],
            targetType = row[targetType],
            targetId = row[targetId],
            summary = row[summary],
            at = row[at],
        )
}
