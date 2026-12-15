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
 * The Tenants slice: a stub, for the agent that ports it to fill in. This file is the only one of the foundation that the slice edits.
 *
 * It owns: `Endpoints/Tenants/…` (except `Post`, which is ported: see `FoundationSlice`), `Endpoints/Org/Get|Me|Settings|Facilities` (except `Facilities/Bookable`)`|Audit|Export`, and `Tenancy/TenantDeletions.cs`, `TenantPurges.cs`, `TenantSuspensions.cs`, with their tests.
 *
 * Endpoints of an organisation are in `r.tenant { get("/Settings") { … }; admin { put<Request>("/Settings", validator) { … } } }`. `core.audit`, `core.quotas`, `core.limits` and
 * `tenant`/`member`/`account` in the endpoint context are the foundation's. The purge job, if the C# has one, is a [BackgroundJob] from [backgroundJobs].
 *
 * Put the slice's endpoints, services, handlers and jobs in files of their own (packages after the C# namespaces, in lower case), and only
 * register them below. Everything here is called already: nothing else has to be wired.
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
