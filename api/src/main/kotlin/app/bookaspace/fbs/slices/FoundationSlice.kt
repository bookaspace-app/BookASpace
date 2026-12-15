package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.endpoints.me.get.registerMeGet
import app.bookaspace.fbs.endpoints.org.units.registerOrgUnits
import app.bookaspace.fbs.endpoints.tenants.post.registerTenantsPost
import app.bookaspace.fbs.http.Routes

/** `/t/{slug}/Units`, `POST /Tenants` and `GET /Me`. */
class FoundationSlice(val core: CoreServices) : Slice() {
    override fun routes(r: Routes) {
        registerOrgUnits(r)
        registerTenantsPost(r)
        registerMeGet(r)
    }
}
