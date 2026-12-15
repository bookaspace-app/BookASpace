@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.fbs.endpoints.org.audit

import app.bookaspace.fbs.data.entities.AuditEntries
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.json.InstantSerializer
import app.bookaspace.fbs.json.UuidSerializer
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

const val DEFAULT_LIMIT = 50
const val MAX_LIMIT = 200

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Audit.Get.Request")
class AuditGetRequest(
    /** Only what was done before this, which is how the next page is asked for: the `at` of the last of the one before. */
    var before: Instant? = null,
    /** How many, from 1 to 200. 50 if left out. */
    var limit: Int? = null,
)

@Serializable
class AuditPerson(val memberId: UUID, val displayName: String)

@Serializable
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

/** `GET /t/{slug}/Audit` */
fun registerOrgAudit(r: Routes) {
    r.tenant {
        admin {
            get<AuditGetRequest>("/Audit") { listAudit() }
        }
    }
}

/**
 * What has been done to the organisation, the latest first, for its admins. People are named as they are now: somebody whose account was
 * erased is a former member.
 */
private suspend fun EndpointContext<AuditGetRequest>.listAudit() {
    val tenantId = tenant.id
    val limit = (req.limit ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
    val before = req.before

    val entries =
        if (before == null) {
            core.db.select(AuditEntries, "WHERE TenantId = ? ORDER BY At DESC LIMIT ?", tenantId, limit)
        } else {
            core.db.select(AuditEntries, "WHERE TenantId = ? AND At < ? ORDER BY At DESC LIMIT ?", tenantId, before, limit)
        }

    val memberIds =
        entries.flatMap { listOf(it.actorMemberId, if (it.targetType == "member") it.targetId else null) }.filterNotNull().distinct()
    val names: Map<UUID, String> =
        if (memberIds.isEmpty()) {
            emptyMap()
        } else {
            core.db.query("SELECT Id, DisplayName FROM TenantMember WHERE TenantId = ? AND Id IN (?)", tenantId, memberIds) { it.uuid(1) to it.string(2) }.toMap()
        }

    fun named(id: UUID?): AuditPerson? = if (id != null && names.containsKey(id)) AuditPerson(id, names.getValue(id)) else null

    sendOk(
        entries.map { e ->
            AuditResponse(
                id = e.id,
                at = e.at,
                actor = named(e.actorMemberId),
                action = e.action,
                summary = e.summary,
                targetType = e.targetType,
                targetId = e.targetId,
                target = if (e.targetType == "member") named(e.targetId) else null,
            )
        },
    )
}
