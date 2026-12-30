@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.endpoints.org.audit

import app.bookaspace.app.CoreServices
import app.bookaspace.audit.AuditEntry
import app.bookaspace.http.Invalid
import app.bookaspace.http.ProblemError
import app.bookaspace.http.queryTime
import app.bookaspace.json.InstantSerializer
import app.bookaspace.json.UuidSerializer
import app.bookaspace.openapi.query
import app.bookaspace.tenancy.adminOnly
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

private const val DEFAULT_LIMIT = 50
private const val MAX_LIMIT = 200

@Serializable
@JsonSchema.Title("OrgAuditGetPerson")
class AuditPerson(val memberId: UUID, val displayName: String)

@Serializable
@JsonSchema.Title("OrgAuditGetResponse")
class AuditResponse(
    val id: UUID,
    val at: Instant,
    /** Who did it. Nobody, if it was done by whoever runs the system. */
    val actor: AuditPerson?,
    val action: String,
    val summary: String,
    val targetType: String?,
    val targetId: UUID?,
    /** Who it was done to, if it was done to a person. */
    val target: AuditPerson?,
)

/**
 * `GET /t/{slug}/audit?before=&limit=`: what has been done to the organisation, the latest first, for its admins. `before` is the `at` of the last of the page
 * before, which is how the next page is asked for; `limit` is 1 to 200, and 50 if left out. People are named as they are now: somebody whose account was erased is a
 * former member.
 */
fun Route.orgAuditRoutes(core: CoreServices) {
    tenantRoutes(core) {
        adminOnly {
            /**
             * What has been done to the organisation, the latest first.
             */
            get("/audit") {
                val tenantId = call.tenantContext.tenant.id
                val limit = (call.request.queryParameters["limit"]?.let { it.toIntOrNull() ?: throw Invalid(listOf(ProblemError("limit", "'limit' must be a whole number."))) } ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
                val before = call.queryTime("before", "'before' must be a date and time.")?.toInstant()

                val entries = core.repos.audit.recent(tenantId, limit, before)
                val memberIds = entries.flatMap { listOf(it.actorMemberId, if (it.targetType == "member") it.targetId else null) }.filterNotNull().distinct()
                val names = core.repos.members.displayNames(tenantId, memberIds)

                fun named(id: UUID?): AuditPerson? = names[id]?.let { AuditPerson(id!!, it) }

                call.respond(entries.map { e -> e.toResponse(actor = named(e.actorMemberId), target = if (e.targetType == "member") named(e.targetId) else null) })
            }
                .query<Instant>("before", "The `at` of the last of the page before")
                .query<Int>("limit", "From 1 to 200, and 50 if left out")
        }
    }
}

private fun AuditEntry.toResponse(actor: AuditPerson?, target: AuditPerson?) =
    AuditResponse(id, occurredAt, actor, action, summary, targetType, targetId, target)
