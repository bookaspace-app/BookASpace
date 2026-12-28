package app.bookaspace.tenancy

import app.bookaspace.data.Repositories
import app.bookaspace.audit.AuditEntry
import java.time.Clock
import java.util.UUID

/**
 * Writes down what admins do, for the organisation's admins to look at. It is written where the thing is done, in the same
 * transaction if there is one, so that what is shown is what happened. The summary is in words and has no name of a person in it.
 */
class AuditLog(repos: Repositories, private val clock: Clock = Clock.systemUTC()) {
    private val audit = repos.audit

    suspend fun write(tenantId: UUID, actorMemberId: UUID?, action: String, summary: String, targetType: String?, targetId: UUID?) {
        audit.add(
            AuditEntry(
                id = UUID.randomUUID(),
                tenantId = tenantId,
                actorMemberId = actorMemberId,
                action = action,
                targetType = targetType,
                targetId = targetId,
                summary = summary.take(500),
                occurredAt = clock.instant(),
            ),
        )
    }
}
