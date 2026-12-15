package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.endpoints.me.get.registerMeGet
import app.bookaspace.fbs.endpoints.org.units.registerOrgUnits
import app.bookaspace.fbs.endpoints.tenants.post.registerTenantsPost
import app.bookaspace.fbs.http.Routes

/**
 * What the foundation ports itself, as the exemplar of a slice and because the test harness needs it: `Endpoints/Org/Units/…`, `Endpoints/Tenants/Post`
 * and `Endpoints/Me/Get`. Nobody else edits this file. (The Tenants slice owns the rest of `Endpoints/Tenants/…`, and the ClerkAccounts slice the
 * tests of `Me/Get`; the endpoints themselves are done.)
 */
class FoundationSlice(val core: CoreServices) : Slice() {
    override fun routes(r: Routes) {
        registerOrgUnits(r)
        registerTenantsPost(r)
        registerMeGet(r)
    }
}
