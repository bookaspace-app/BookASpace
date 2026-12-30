package app.bookaspace.endpoints.tenants.post

import app.bookaspace.data.isDuplicate
import app.bookaspace.app.CoreServices
import app.bookaspace.http.Refusal
import app.bookaspace.http.postJson
import app.bookaspace.openapi.refuses
import app.bookaspace.openapi.responds
import app.bookaspace.ratelimiting.limited
import app.bookaspace.tenancy.clerkRoutes
import app.bookaspace.tenancy.currentAccount
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import app.bookaspace.http.RateLimitPolicies
import app.bookaspace.http.Rules
import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.tenants.Tenant
import app.bookaspace.tenancy.Slugs
import app.bookaspace.tenancy.CALLING_CODE
import app.bookaspace.tenancy.TimeZones
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
@JsonSchema.Title("TenantsPostRequest")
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
@JsonSchema.Title("TenantsPostResponse")
class Response(val slug: String, val name: String, val timeZone: String)

private val requestRules: Rules<Request> = {
    check(it.name.trim().length in 2..100, "name", "The name has to be between 2 and 100 characters.")
    check(
        Slugs.isValid(it.slug),
        "slug",
        "The address can only have lower case letters, digits and hyphens, from 3 to 63 characters, and starts and ends with a letter or digit.",
    )
    check(it.timeZone.isNullOrBlank() || TimeZones.isKnown(it.timeZone), "timeZone", "That is not a time zone this server knows.")
    check(it.defaultCountryCode.isNullOrBlank() || CALLING_CODE.matches(it.defaultCountryCode!!), "defaultCountryCode", "The calling code is 1 to 4 digits, without a plus.")
}

/** `POST /tenants`: anyone signed in can make an organisation, and becomes its admin. */
fun Route.tenantsPostRoutes(core: CoreServices) {
    clerkRoutes(core) {
        limited(RateLimitPolicies.CREATE_ORGANIZATION) {
            postJson<Request>("/tenants", requestRules) { request ->
                val account = call.currentAccount(core).get() ?: return@postJson call.respond(HttpStatusCode.Unauthorized)

                val slug = request.slug
                if (Slugs.isReserved(slug)) throw Refusal(400, "slug-reserved", "That address can't be used.", field = "slug")

                val now = core.clock.instant()
                val tenant = Tenant(
                    id = UUID.randomUUID(),
                    slug = slug,
                    name = request.name.trim(),
                    timeZone = if (request.timeZone.isNullOrBlank()) "UTC" else request.timeZone!!.trim(),
                    defaultCountryCode = if (request.defaultCountryCode.isNullOrBlank()) "65" else request.defaultCountryCode!!.trim(),
                    createdByAccountId = account.id,
                    createdAt = now,
                )
                val admin = Member(
                    id = UUID.randomUUID(),
                    tenantId = tenant.id,
                    accountId = account.id,
                    displayName = account.memberName ?: "Admin",
                    role = MemberRole.Admin,
                    createdAt = now,
                )

                val tooMany =
                    try {
                        core.db.transaction {
                            // Counting the organisations they have made is only right if nobody else is making one for them at the same moment, so the account is locked first
                            checkNotNull(core.repos.accounts.lock(account.id)) { "The account is gone." }
                            if (core.repos.tenants.countCreatedBy(account.id) >= core.settings.limits.maxTenantsPerUser) return@transaction true

                            core.repos.tenants.insert(tenant)
                            core.repos.members.insert(admin)
                            core.audit.write(tenant.id, admin.id, "tenant.created", "Made the organisation.", "tenant", tenant.id)
                            false
                        }
                    } catch (e: Exception) {
                        if (!e.isDuplicate()) throw e
                        throw Refusal(409, "slug-taken", "That address is taken.", field = "slug")
                    }

                if (tooMany) throw Refusal(403, "tenant-limit", "You can make up to ${core.settings.limits.maxTenantsPerUser} organizations.")

                core.metrics.tenantsCreated.add(1)
                call.respond(HttpStatusCode.Created, Response(tenant.slug, tenant.name, tenant.timeZone))
            }.refuses(HttpStatusCode.Forbidden, "They have made as many organisations as they can").responds<Response>(HttpStatusCode.Created)
        }
    }
}
