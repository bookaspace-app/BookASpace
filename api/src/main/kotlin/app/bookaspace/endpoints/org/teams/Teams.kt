@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.endpoints.org.teams

import app.bookaspace.json.UuidSerializer
import app.bookaspace.tenants.Team
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class TeamResponse(val id: UUID, val name: String) {
    companion object {
        fun from(team: Team) = TeamResponse(team.id, team.name)
    }
}

/** The body of adding a team and of renaming one. */
@Serializable
class TeamRequest(val name: String = "")
