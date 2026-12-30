@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.org.teams

import app.bookaspace.http.Refusal
import app.bookaspace.json.UuidSerializer
import app.bookaspace.tenants.Team
import app.bookaspace.tenants.TenantRepository
import io.ktor.openapi.JsonSchema
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("OrgTeamsTeamResponse")
class TeamResponse(val id: UUID, val name: String) {
    companion object {
        fun from(team: Team) = TeamResponse(team.id, team.name)
    }
}

/** The body of adding a team and of renaming one. */
@Serializable
class TeamRequest(val name: String = "")

/** A 400 on [field] unless every one of [ids] is a team of the organisation: anything else would put someone or something in another organisation's team. */
suspend fun TenantRepository.requireTeams(tenantId: UUID, ids: Collection<UUID>, field: String) {
    if (!hasTeams(tenantId, ids)) throw Refusal(400, "team-unknown", "That isn't one of this organisation's teams.", field = field)
}
