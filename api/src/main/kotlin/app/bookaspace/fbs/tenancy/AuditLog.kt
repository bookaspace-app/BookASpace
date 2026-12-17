package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.AuditEntries
import app.bookaspace.fbs.data.entities.AuditEntry
import java.time.Clock
import java.util.UUID

/**
 * Writes down what admins do, for the organisation's admins to look at. It is written where the thing is done, in the same
 * transaction if there is one, so that what is shown is what happened. The summary is in words and has no name of a person in it.
 */
class AuditLog(private val db: Database, private val clock: Clock = Clock.systemUTC()) {
    suspend fun write(tenantId: UUID, actorMemberId: UUID?, action: String, summary: String, targetType: String?, targetId: UUID?) {
        db.transaction {
            AuditEntries.insert(
                AuditEntry(
                    id = UUID.randomUUID(),
                    tenantId = tenantId,
                    actorMemberId = actorMemberId,
                    action = action,
                    targetType = targetType,
                    targetId = targetId,
                    summary = summary.take(500),
                    at = clock.instant(),
                ),
            )
        }
    }
}
