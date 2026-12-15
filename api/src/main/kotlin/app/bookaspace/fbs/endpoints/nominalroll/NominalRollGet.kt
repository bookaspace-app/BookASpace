package app.bookaspace.fbs.endpoints.nominalroll

import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes

/** `GET /NominalRoll`: who is on the roster, once for each phone number. */
fun registerNominalRoll(r: Routes) {
    r.cookie {
        get("/NominalRoll") { list() }
    }
}

private suspend fun EndpointContext<NoRequest>.list() {
    sendOk(core.nominalRollRepository.getList().distinctBy { it.phone })
}
