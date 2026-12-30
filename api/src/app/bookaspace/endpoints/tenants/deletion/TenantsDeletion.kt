@file:UseSerializers(InstantSerializer::class)

package app.bookaspace.endpoints.tenants.deletion

import app.bookaspace.app.CoreServices
import app.bookaspace.http.Invalid
import app.bookaspace.http.Refusal
import app.bookaspace.http.ProblemError
import app.bookaspace.http.postJson
import app.bookaspace.json.InstantSerializer
import app.bookaspace.openapi.named
import app.bookaspace.openapi.responds
import app.bookaspace.tenancy.DeletionOutcome
import app.bookaspace.tenancy.TenantDeletions
import app.bookaspace.tenancy.account
import app.bookaspace.tenancy.clerkRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("TenantsDeletionPostRequest")
class DeletionPostRequest(
    /** The address of the organisation again, as it is typed to say that this is what is meant. */
    val confirm: String = "",
)

@Serializable
@JsonSchema.Title("TenantsDeletionPostResponse")
class DeletionPostResponse(
    /** The earliest it is deleted for good. Until then its admins can restore it. */
    val deleteAfter: Instant,
)

/**
 * `POST` and `DELETE /tenants/{slug}/deletion`: an admin asks for their organisation to be deleted, and nobody can use it from then, and it is deleted for good
 * after `Limits:DeletionGraceDays`, unless an admin takes that back.
 */
fun Route.tenantsDeletionRoutes(core: CoreServices) {
    val deletions = TenantDeletions(core.repos, core.settings.limits, core.clock)

    clerkRoutes(core) {
        postJson<DeletionPostRequest>("/tenants/{slug}/deletion") { request ->
            val slug = call.parameters["slug"]!!
            if (request.confirm.trim() != slug) throw Invalid(listOf(ProblemError("confirm", "Type the address of the organisation to say that you mean it.")))

            val (outcome, deleteAfter) = deletions.request(slug, call.account(core).id)
            when (outcome) {
                DeletionOutcome.NotFound -> call.respond(HttpStatusCode.NotFound)
                DeletionOutcome.NotInThatState -> throw Refusal(409, "not-active", "It can't be deleted now: it is to be deleted already, or has been suspended.")
                DeletionOutcome.Changed -> call.respond(DeletionPostResponse(deleteAfter!!))
            }
        }.responds<DeletionPostResponse>().named("TenantsDeletionPostEndpoint")

        delete("/tenants/{slug}/deletion") {
            when (deletions.restore(call.parameters["slug"]!!, call.account(core).id)) {
                DeletionOutcome.NotFound -> call.respond(HttpStatusCode.NotFound)
                DeletionOutcome.NotInThatState -> throw Refusal(409, "not-pending-deletion", "It isn't to be deleted.")
                DeletionOutcome.Changed -> call.respond(HttpStatusCode.NoContent)
            }
        }.named("TenantsDeletionDeleteEndpoint")
    }
}
