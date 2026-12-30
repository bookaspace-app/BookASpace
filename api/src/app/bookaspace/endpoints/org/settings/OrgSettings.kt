package app.bookaspace.endpoints.org.settings

import app.bookaspace.app.CoreServices
import app.bookaspace.http.Refusal
import app.bookaspace.http.putJson
import app.bookaspace.http.Rules
import app.bookaspace.openapi.responds
import app.bookaspace.tenancy.CALLING_CODE
import app.bookaspace.tenancy.TimeZones
import app.bookaspace.tenancy.adminOnly
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import app.bookaspace.tenants.Tenant
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable

@Serializable
@JsonSchema.Title("OrgSettingsGetResponse")
class SettingsResponse(
    val name: String,
    val timeZone: String,
    val defaultCountryCode: String,
    val slotMinutes: Int,
    /** Whether someone who joins with an invite waits for an admin to let them in. */
    val requireApproval: Boolean,
    /** Whether members imported from before accounts existed can still claim their rows. It can be turned off, but not back on. */
    val claimingEnabled: Boolean,
) {
    companion object {
        fun of(t: Tenant) = SettingsResponse(t.name, t.timeZone, t.defaultCountryCode, t.slotMinutes, t.requiresApproval, t.isClaimingEnabled)
    }
}

@Serializable
@JsonSchema.Title("OrgSettingsPutRequest")
class SettingsPutRequest(
    val name: String = "",
    val timeZone: String = "",
    val defaultCountryCode: String = "",
    /** 15, 30 or 60: the length of the smallest slot bookings start and end on. */
    val slotMinutes: Int = 0,
    val requireApproval: Boolean = false,
    /** Whether imported members can still claim. Leave it out to keep it as it is. It can be turned off, but not back on. */
    val claimingEnabled: Boolean? = null,
)

private val putRules: Rules<SettingsPutRequest> = {
    check(it.name.trim().length in 2..100, "name", "The name has to be between 2 and 100 characters.")
    check(TimeZones.isKnown(it.timeZone), "timeZone", "That is not a time zone this server knows.")
    check(CALLING_CODE.matches(it.defaultCountryCode), "defaultCountryCode", "The calling code is 1 to 4 digits, without a plus.")
    check(it.slotMinutes == 15 || it.slotMinutes == 30 || it.slotMinutes == 60, "slotMinutes", "A slot is 15, 30 or 60 minutes.")
}

/** `GET` and `PUT /t/{slug}/settings`: what only the admins of an organisation can read and change. */
fun Route.orgSettingsRoutes(core: CoreServices) {
    tenantRoutes(core) {
        adminOnly {
            get("/settings") { call.respond(SettingsResponse.of(call.tenantContext.tenant)) }

            putJson<SettingsPutRequest>("/settings", putRules) { request ->
                val context = call.tenantContext
                val before = context.tenant
                val claimEnabled = request.claimingEnabled ?: before.isClaimingEnabled
                if (claimEnabled && !before.isClaimingEnabled) {
                    throw Refusal(400, "claim-cannot-enable", "Claiming places can be turned off, and not on again.", field = "claimingEnabled")
                }

                val after =
                    before.copy(
                        name = request.name.trim(),
                        timeZone = request.timeZone.trim(),
                        defaultCountryCode = request.defaultCountryCode.trim(),
                        slotMinutes = request.slotMinutes,
                        requiresApproval = request.requireApproval,
                        isClaimingEnabled = claimEnabled,
                        updatedAt = core.clock.instant(),
                    )
                val changes =
                    listOf(
                        (after.name != before.name) to "name",
                        (after.timeZone != before.timeZone) to "time zone",
                        (after.defaultCountryCode != before.defaultCountryCode) to "calling code",
                        (after.slotMinutes != before.slotMinutes) to "shortest booking",
                        (after.requiresApproval != before.requiresApproval) to "whether people who join wait to be let in",
                        (after.isClaimingEnabled != before.isClaimingEnabled) to "claiming places from the previous version",
                    ).filter { it.first }.map { it.second }

                core.db.transaction {
                    core.repos.tenants.updateSettings(after)
                    if (changes.isNotEmpty()) {
                        core.audit.write(after.id, context.member.id, "settings.changed", "Changed the settings: ${changes.joinToString(", ")}.", "tenant", after.id)
                    }
                }

                call.respond(SettingsResponse.of(after))
            }.responds<SettingsResponse>()
        }
    }
}
