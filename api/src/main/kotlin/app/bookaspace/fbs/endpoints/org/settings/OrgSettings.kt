package app.bookaspace.fbs.endpoints.org.settings

import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.tenancy.TimeZones
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class SettingsResponse(
    val name: String,
    val timeZone: String,
    val defaultCountryCode: String,
    val slotMinutes: Int,
    /** Whether someone who joins with an invite waits for an admin to let them in. */
    val requireApproval: Boolean,
    /** Whether members imported from the old version can still claim their rows. It can be turned off, but not back on. */
    val legacyClaimEnabled: Boolean,
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Settings.Put.Request")
class SettingsPutRequest(
    var name: String = "",
    var timeZone: String = "",
    var defaultCountryCode: String = "",
    /** 15, 30 or 60: the length of the smallest slot bookings start and end on. */
    var slotMinutes: Int = 0,
    var requireApproval: Boolean = false,
    /** Whether imported members can still claim. Leave it out to keep it as it is. It can be turned off, but not back on. */
    var legacyClaimEnabled: Boolean? = null,
)

private val putValidator = validator<SettingsPutRequest> {
    ruleFor("name", { it.name }) { must { it.trim().length in 2..100 }.withMessage("The name has to be between 2 and 100 characters.") }
    ruleFor("timeZone", { it.timeZone }) { must { TimeZones.isKnown(it) }.withMessage("That is not a time zone this server knows.") }
    ruleFor(SettingsPutRequest::defaultCountryCode) { matches("^[0-9]{1,4}$").withMessage("The calling code is 1 to 4 digits, without a plus.") }
    ruleFor("slotMinutes", { it.slotMinutes }) { must { it == 15 || it == 30 || it == 60 }.withMessage("A slot is 15, 30 or 60 minutes.") }
}

/** `GET` and `PUT /t/{slug}/Settings`: what only the admins of an organisation can read and change. */
fun registerOrgSettings(r: Routes) {
    r.tenant {
        admin {
            get("/Settings") { getSettings() }
            put<SettingsPutRequest>("/Settings", putValidator) { putSettings() }
        }
    }
}

private suspend fun EndpointContext<NoRequest>.getSettings() {
    val t = tenant
    sendOk(SettingsResponse(t.name, t.timeZone, t.defaultCountryCode, t.slotMinutes, t.requireApproval, t.legacyClaimEnabled))
}

private suspend fun EndpointContext<SettingsPutRequest>.putSettings() {
    val before = tenant
    val id = before.id
    val claimEnabled = req.legacyClaimEnabled ?: before.legacyClaimEnabled
    if (claimEnabled && !before.legacyClaimEnabled) {
        addError(SettingsPutRequest::legacyClaimEnabled, "Claiming places can be turned off, and not on again.", "claim-cannot-enable")
        return sendErrors(400)
    }

    val name = req.name.trim()
    val timeZone = req.timeZone.trim()
    val countryCode = req.defaultCountryCode.trim()
    core.db.execute(
        "UPDATE Tenant SET Name = ?, TimeZone = ?, DefaultCountryCode = ?, SlotMinutes = ?, RequireApproval = ?, LegacyClaimEnabled = ? WHERE Id = ?",
        name,
        timeZone,
        countryCode,
        req.slotMinutes,
        req.requireApproval,
        claimEnabled,
        id,
    )

    val changes =
        listOf(
            (name != before.name) to "name",
            (timeZone != before.timeZone) to "time zone",
            (countryCode != before.defaultCountryCode) to "calling code",
            (req.slotMinutes != before.slotMinutes) to "shortest booking",
            (req.requireApproval != before.requireApproval) to "whether people who join wait to be let in",
            (claimEnabled != before.legacyClaimEnabled) to "claiming places from the previous version",
        ).filter { it.first }.map { it.second }
    if (changes.isNotEmpty()) {
        core.audit.write(id, member.id, "settings.changed", "Changed the settings: ${changes.joinToString(", ")}.", "tenant", id)
    }

    sendOk(SettingsResponse(name, timeZone, countryCode, req.slotMinutes, req.requireApproval, claimEnabled))
}
