package app.bookaspace.fbs.endpoints.tenants.post

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.data.entities.UserAccounts
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.http.Refusal
import app.bookaspace.fbs.http.postJson
import app.bookaspace.fbs.ratelimiting.limited
import app.bookaspace.fbs.tenancy.clerkRoutes
import app.bookaspace.fbs.tenancy.currentAccount
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import app.bookaspace.fbs.http.RateLimitPolicies
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.tenancy.MemberNames
import app.bookaspace.fbs.tenancy.Slugs
import app.bookaspace.fbs.tenancy.TimeZones
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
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
fun Route.tenantsPostRoutes(core: CoreServices) {
    clerkRoutes(core) {
        limited(RateLimitPolicies.CREATE_ORGANIZATION) {
            postJson<Request>("/Tenants", requestValidator) { request ->
                val account = call.currentAccount(core).get() ?: return@postJson call.respond(HttpStatusCode.Unauthorized)

                val slug = request.slug
                if (Slugs.isReserved(slug)) throw Refusal(400, "slug-reserved", "That address can't be used.", field = "slug")

                val accountId = account.id
                val tenant = Tenant(
                    id = UUID.randomUUID(),
                    slug = slug,
                    name = request.name.trim(),
                    timeZone = if (request.timeZone.isNullOrBlank()) "UTC" else request.timeZone!!.trim(),
                    defaultCountryCode = if (request.defaultCountryCode.isNullOrBlank()) "65" else request.defaultCountryCode!!.trim(),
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

                val tooMany =
                    try {
                        core.db.transaction {
                            // Counting the tenants they have made is only right if nobody else is making one for them at the same moment, so the account is locked
                            // first, and what they have is read with a locking read, as a plain one would see how things were when the transaction began
                            check(UserAccounts.select(UserAccounts.id).where { UserAccounts.id eq accountId }.forUpdate().toList().isNotEmpty()) { "The account is gone." }
                            val count = Tenants.select(Tenants.id).where { Tenants.createdByUserId eq accountId }.forUpdate().toList().size
                            if (count >= core.limits.maxTenantsPerUser) return@transaction true

                            Tenants.insert(tenant)
                            TenantMembers.insert(admin)
                            core.audit.write(tenant.id, admin.id, "tenant.created", "Made the organisation.", "tenant", tenant.id)
                            false
                        }
                    } catch (e: Exception) {
                        if (!e.isDuplicate()) throw e
                        throw Refusal(409, "slug-taken", "That address is taken.", field = "slug")
                    }

                if (tooMany) throw Refusal(403, "tenant-limit", "You can make up to ${core.limits.maxTenantsPerUser} organizations.")

                core.metrics.tenantsCreated.add(1)
                call.respond(HttpStatusCode.Created, Response(tenant.slug, tenant.name, tenant.timeZone))
            }
        }
    }
}
