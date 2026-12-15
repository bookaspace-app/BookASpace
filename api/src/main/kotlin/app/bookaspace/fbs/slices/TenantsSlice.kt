package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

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
    override fun routes(r: Routes) {
        // TODO(Tenants): register the endpoints, by who may call them:
        //   r.anonymous { post<Request>("/Path", validator) { ... } }
        //   r.cookie(claim = "Phone") { get("/Path") { ... } }
        //   r.clerk { get("/Path") { ... } }
        //   r.tenant { get("/Path") { ... }; admin { post<Request>("/Path", validator) { ... } } }
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList() // TODO(Tenants): the handlers of this slice's message types, if any

    override fun backgroundJobs(): List<BackgroundJob> = emptyList() // TODO(Tenants): BackgroundJob("name") { ... } for what runs for as long as the application does

    override fun startupChecks(): List<StartupCheck> = emptyList() // TODO(Tenants): what has to hold before requests are served
}
