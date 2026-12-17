package app.bookaspace.endpoints.tenants

import app.bookaspace.app.CoreServices
import app.bookaspace.endpoints.org.audit.orgAuditRoutes
import app.bookaspace.endpoints.org.export.orgExportRoutes
import app.bookaspace.endpoints.org.facilities.orgFacilitiesRoutes
import app.bookaspace.endpoints.org.get.orgGetRoutes
import app.bookaspace.endpoints.org.me.put.orgMePutRoutes
import app.bookaspace.endpoints.org.settings.orgSettingsRoutes
import app.bookaspace.endpoints.tenants.deletion.tenantsDeletionRoutes
import io.ktor.server.routing.Route

/** The Tenants slice's routes: asking for an organisation to be deleted, and `/t/{slug}` with its Me, Settings, Facilities, Audit and Export. */
fun Route.tenantsRoutes(core: CoreServices) {
    tenantsDeletionRoutes(core)
    orgGetRoutes(core)
    orgMePutRoutes(core)
    orgSettingsRoutes(core)
    orgFacilitiesRoutes(core)
    orgAuditRoutes(core)
    orgExportRoutes(core)
}
