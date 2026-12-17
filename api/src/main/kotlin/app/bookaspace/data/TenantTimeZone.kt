package app.bookaspace.data

import app.bookaspace.data.entities.Tenant
import java.time.DateTimeException
import java.time.ZoneId
import java.time.ZoneOffset

object TenantTimeZone {
    /**
     * The tenant's time zone, or UTC when the host doesn't know it, as with a minimal image with no time zone
     * data. A missing zone still shows the right moments, in UTC, and does not stop the request.
     */
    fun of(tenant: Tenant): ZoneId = zoneOf(tenant.timeZone)

    fun of(tenant: app.bookaspace.tenants.Tenant): ZoneId = zoneOf(tenant.timeZone)

    private fun zoneOf(name: String): ZoneId =
        try {
            ZoneId.of(name)
        } catch (_: DateTimeException) {
            ZoneOffset.UTC
        }
}
