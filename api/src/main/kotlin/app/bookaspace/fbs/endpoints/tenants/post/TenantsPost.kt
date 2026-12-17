package app.bookaspace.fbs.endpoints.tenants.post

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.data.legacy.Tenants
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.RateLimitPolicies
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.tenancy.MemberNames
import app.bookaspace.fbs.tenancy.Slugs
import app.bookaspace.fbs.tenancy.TimeZones
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Tenants.Post.Request")
class Request(
    /** What it is called to people. */
    var name: String = "",
    /** What it is called in addresses: `/t/{slug}`. Lower case letters, digits and hyphens. */
    var slug: String = "",
    /** An IANA time zone, such as `Asia/Singapore`, that times are shown, and bookings made, in. UTC if left out. */
    var timeZone: String? = null,
    /** The calling code, without the plus, that phone numbers without one are taken to be in. */
    var defaultCountryCode: String? = null,
)

@Serializable
class Response(val slug: String, val name: String, val timeZone: String)

private val requestValidator = validator<Request> {
    ruleFor(Request::name) { must { it.trim().length in 2..100 }.withMessage("The name has to be between 2 and 100 characters.") }
    ruleFor(Request::slug) {
        must { Slugs.isValid(it) }
            .withMessage("The address can only have lower case letters, digits and hyphens, from 3 to 63 characters, and starts and ends with a letter or digit.")
    }
    ruleFor(Request::timeZone) { must { TimeZones.isKnown(it) }.whenever { !it.timeZone.isNullOrBlank() }.withMessage("That is not a time zone this server knows.") }
    ruleFor(Request::defaultCountryCode) {
        matches("^[0-9]{1,4}$").whenever { !it.defaultCountryCode.isNullOrBlank() }.withMessage("The calling code is 1 to 4 digits, without a plus.")
    }
}

/** `POST /Tenants`: anyone signed in can make an organisation, and becomes its admin. */
fun registerTenantsPost(r: Routes) {
    r.clerk {
        post<Request>("/Tenants", requestValidator, policy = RateLimitPolicies.CREATE_ORGANIZATION) { makeTenant() }
    }
}

private enum class Made { Created, TooMany }

private suspend fun EndpointContext<Request>.makeTenant() {
    val account = currentAccount() ?: return sendUnauthorized()

    val slug = req.slug
    if (Slugs.isReserved(slug)) {
        addError(Request::slug, "That address can't be used.", "slug-reserved")
        return sendErrors(400)
    }

    val accountId = account.id
    val tenant = Tenant(
        id = UUID.randomUUID(),
        slug = slug,
        name = req.name.trim(),
        timeZone = if (req.timeZone.isNullOrBlank()) "UTC" else req.timeZone!!.trim(),
        defaultCountryCode = if (req.defaultCountryCode.isNullOrBlank()) "65" else req.defaultCountryCode!!.trim(),
        createdByUserId = accountId,
        createdAt = core.clock.instant(),
    )
    val admin = TenantMember(
        id = UUID.randomUUID(),
        tenantId = tenant.id,
        userId = accountId,
        displayName = MemberNames.of(account) ?: "Admin",
        role = MemberRole.Admin,
        status = MemberStatus.Active,
        createdAt = core.clock.instant(),
    )

    val db = core.db
    val made =
        try {
            db.legacyTransaction {
                // Counting the tenants they have made is only right if nobody else is making one for them at the
                // same moment, so the account is locked first, and what they have is read with a locking read, as a
                // plain one would see how things were when the transaction began
                db.query("SELECT Id FROM UserAccount WHERE Id = ? FOR UPDATE", accountId) { it.string(1) }
                val count = db.query("SELECT Id FROM Tenant WHERE CreatedByUserId = ? FOR UPDATE", accountId) { it.string(1) }.size
                if (count >= core.limits.maxTenantsPerUser) return@legacyTransaction Made.TooMany

                db.insert(Tenants, tenant)
                db.insert(TenantMembers, admin)
                core.audit.write(tenant.id, admin.id, "tenant.created", "Made the organisation.", "tenant", tenant.id)
                Made.Created
            }
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e
            addError(Request::slug, "That address is taken.", "slug-taken")
            return sendErrors(409)
        }

    if (made == Made.TooMany) {
        addError("You can make up to ${core.limits.maxTenantsPerUser} organizations.", "tenant-limit")
        return sendErrors(403)
    }

    core.metrics.tenantsCreated.add(1)
    sendResponse(Response(tenant.slug, tenant.name, tenant.timeZone), 201)
}
