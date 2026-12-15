@file:UseSerializers(InstantSerializer::class)

package app.bookaspace.fbs.endpoints.tenants.deletion

import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.json.InstantSerializer
import app.bookaspace.fbs.tenancy.DeletionOutcome
import app.bookaspace.fbs.tenancy.TenantDeletions
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Tenants.Deletion.Post.Request")
class DeletionPostRequest(
    var slug: String = "",
    /** The address of the organisation again, as it is typed to say that this is what is meant. */
    var confirm: String = "",
)

@Serializable
class DeletionPostResponse(
    /** The earliest it is deleted for good. Until then its admins can restore it. */
    val deleteAfter: Instant,
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Tenants.Deletion.Delete.Request")
class DeletionDeleteRequest(var slug: String = "")

private val postValidator = validator<DeletionPostRequest> {
    ruleFor("confirm", { it.confirm }) {
        must { r, confirm -> confirm.trim() == r.slug }.withMessage("Type the address of the organisation to say that you mean it.")
    }
}

/** `POST` and `DELETE /Tenants/{slug}/Deletion`: an admin asks for their organisation to be deleted, or takes that back. */
fun registerTenantsDeletion(r: Routes, deletions: TenantDeletions) {
    r.clerk {
        post<DeletionPostRequest>("/Tenants/{slug}/Deletion", postValidator) { requestDeletion(deletions) }
        delete<DeletionDeleteRequest>("/Tenants/{slug}/Deletion") { restoreDeletion(deletions) }
    }
}

/**
 * An admin asks for their organisation to be deleted: nobody can use it from then, and it is deleted for good after
 * `Limits:DeletionGraceDays`, unless an admin restores it.
 */
private suspend fun EndpointContext<DeletionPostRequest>.requestDeletion(deletions: TenantDeletions) {
    val account = currentAccount() ?: return sendUnauthorized()

    val (outcome, deleteAfter) = deletions.request(req.slug, account.id)
    when (outcome) {
        DeletionOutcome.NotFound -> return sendNotFound()
        DeletionOutcome.NotInThatState -> {
            addError("It can't be deleted now: it is to be deleted already, or has been suspended.", "not-active")
            return sendErrors(409)
        }
        DeletionOutcome.Changed -> Unit
    }

    sendOk(DeletionPostResponse(deleteAfter!!))
}

/** An admin takes back asking for their organisation to be deleted, while it is still there. */
private suspend fun EndpointContext<DeletionDeleteRequest>.restoreDeletion(deletions: TenantDeletions) {
    val account = currentAccount() ?: return sendUnauthorized()

    when (deletions.restore(req.slug, account.id)) {
        DeletionOutcome.NotFound -> return sendNotFound()
        DeletionOutcome.NotInThatState -> {
            addError("It isn't to be deleted.", "not-pending-deletion")
            return sendErrors(409)
        }
        DeletionOutcome.Changed -> Unit
    }

    sendNoContent()
}
