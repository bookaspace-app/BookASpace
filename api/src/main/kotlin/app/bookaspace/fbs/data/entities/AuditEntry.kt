package app.bookaspace.fbs.data.entities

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
