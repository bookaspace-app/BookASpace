package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.endpoints.org.audit.registerOrgAudit
import app.bookaspace.fbs.endpoints.org.export.registerOrgExport
import app.bookaspace.fbs.endpoints.org.facilities.registerOrgFacilities
import app.bookaspace.fbs.endpoints.org.get.registerOrgGet
import app.bookaspace.fbs.endpoints.org.me.put.registerOrgMePut
import app.bookaspace.fbs.endpoints.org.settings.registerOrgSettings
import app.bookaspace.fbs.endpoints.tenants.deletion.registerTenantsDeletion
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.tenancy.TenantDeletions
import app.bookaspace.fbs.tenancy.TenantPurges
import app.bookaspace.fbs.tenancy.TenantSuspensions

/**
 * The Tenants slice: asking for an organisation to be deleted and taking that back, its settings, facilities, audit log and export (`/Tenants/{slug}/Deletion`,
 * `/t/{slug}`, `/t/{slug}/Me`, `/Settings`, `/Facilities`, `/Audit`, `/Export`), and the services behind them that the migrator also uses: [TenantDeletions],
 * [TenantPurges] and [TenantSuspensions].
 *
 * Endpoints of an organisation are in `r.tenant { get("/Settings") { … }; admin { put<Request>("/Settings", validator) { … } } }`.
 */
class TenantsSlice(val core: CoreServices) : Slice() {
    /** The asking for an organisation to be deleted, and taking that back. */
    val deletions: TenantDeletions by lazy { TenantDeletions(core.db, core.limits, core.clock) }

    /** Deleting for good (for the migrator, which makes its own over its own database). */
    val purges: TenantPurges by lazy { TenantPurges(core.db) }

    /** Suspending an organisation (for the migrator, which makes its own over its own database). */
    val suspensions: TenantSuspensions by lazy { TenantSuspensions(core.db, core.clock) }

    override fun routes(r: Routes) {
        registerTenantsDeletion(r, deletions)
        registerOrgGet(r)
        registerOrgMePut(r)
        registerOrgSettings(r)
        registerOrgFacilities(r)
        registerOrgAudit(r)
        registerOrgExport(r)
    }
}
