package app.bookaspace.tenancy

import app.bookaspace.accounts.Account
import app.bookaspace.app.CoreServices
import app.bookaspace.auth.AuthProviders
import app.bookaspace.auth.Principal
import app.bookaspace.auth.clerk.CurrentAccount
import app.bookaspace.http.respondProblem
import app.bookaspace.members.MemberStatus
import app.bookaspace.openapi.needsSignIn
import app.bookaspace.openapi.refuses
import app.bookaspace.tenants.TenantStatus
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RouteSelector
import io.ktor.server.routing.RouteSelectorEvaluation
import io.ktor.server.routing.RoutingResolveContext
import io.ktor.server.routing.route
import io.ktor.util.AttributeKey

private val CurrentAccountKey = AttributeKey<CurrentAccount>("bookaspace.current.account")
private val TenantContextKey = AttributeKey<TenantContext>("bookaspace.tenant.context")

/** Who is signed in, as an account, which is made the first time they are seen (one for the request). `get()` is null if they aren't signed in with Clerk. */
fun ApplicationCall.currentAccount(core: CoreServices): CurrentAccount =
    attributes.computeIfAbsent(CurrentAccountKey) { CurrentAccount(core.repos, core.metrics, core.clock, principal<Principal>()) }

/** The organisation in the address and who in it is making the request, for a route in [tenantRoutes]. */
val ApplicationCall.tenantContext: TenantContext
    get() = attributes.getOrNull(TenantContextKey) ?: error("The organisation is not known: the route has to be in tenantRoutes { }, which finds it before anything runs.")

/** Whoever is making the request, as an account: for a route in [clerkRoutes], where there always is one. */
suspend fun ApplicationCall.account(core: CoreServices): Account =
    currentAccount(core).get() ?: error("There is no account: the route has to be in clerkRoutes { } and the account must not have been deleted.")

/**
 * Finds the organisation in the address, and the member of it who is making the request, before the endpoint's request is read, so that a stranger is
 * told 404 whatever they sent. The endpoint is then only reached by an active member of an active organisation, who is in [tenantContext]:
 *
 * - not signed in as an account, 401; a stranger, someone who has left, or an organisation that isn't there: 404 (the same, so addresses can't be tried to find which exist);
 * - a member who waits for approval: 403 `pending`; an organisation that is to be deleted: 403 `pending-deletion`; an organisation or a member that can't be used: 403 `unavailable`.
 */
val TenantAccess =
    createRouteScopedPlugin("TenantAccess", ::TenantAccessConfig) {
        val core = pluginConfig.core
        on(AuthenticationChecked) { call ->
            val account = call.currentAccount(core).get()
            if (account == null) {
                call.respond(HttpStatusCode.Unauthorized)
                return@on
            }

            // The slug is looked up as it is written: the column is case-sensitive (utf8mb4_bin)
            val tenant = call.parameters["slug"]?.let { core.repos.tenants.findBySlug(it) }
            val member = tenant?.let { core.repos.members.findByAccount(it.id, account.id) }

            when {
                tenant == null || member == null || member.status == MemberStatus.Removed -> call.respond(HttpStatusCode.NotFound)
                member.status == MemberStatus.Pending -> call.respondProblem(403, "Waiting for approval", "An admin has to let you in first.", "pending")
                member.status == MemberStatus.Active && tenant.status == TenantStatus.PendingDeletion ->
                    call.respondProblem(
                        403,
                        "Scheduled for deletion",
                        "An admin asked for this organisation to be deleted, and it can be restored until then.",
                        "pending-deletion",
                    )
                member.status != MemberStatus.Active || tenant.status != TenantStatus.Active ->
                    call.respondProblem(403, "Not available", "This organisation is not available.", "unavailable")
                else -> call.attributes.put(TenantContextKey, TenantContext(tenant, member, account))
            }
        }
    }

class TenantAccessConfig {
    lateinit var core: CoreServices
}

/** For what only an admin of the organisation can do: anybody else is told 403 `admin-only`. Inside [tenantRoutes], after the organisation is found. */
val AdminOnlyAccess =
    createRouteScopedPlugin("AdminOnlyAccess") {
        on(AuthenticationChecked) { call ->
            val context = call.attributes.getOrNull(TenantContextKey) ?: return@on // answered already
            if (!context.isAdmin) call.respondProblem(403, "Admins only", "Only an admin can do this.", "admin-only")
        }
    }

private class TransparentSelector(private val label: String) : RouteSelector() {
    override suspend fun evaluate(context: RoutingResolveContext, segmentIndex: Int): RouteSelectorEvaluation = RouteSelectorEvaluation.Transparent

    override fun toString(): String = "($label)"
}

/**
 * The routes of people who are signed in with Clerk: a 401 (with `WWW-Authenticate`) for anybody else. Only there when Clerk is turned on (nothing for Clerk is
 * registered otherwise, so the paths are a 404).
 */
fun Route.clerkRoutes(core: CoreServices, build: Route.() -> Unit) {
    if (core.settings.clerk.enabled) authenticate(AuthProviders.CLERK, build = build).needsSignIn()
}

/**
 * The routes of an organisation, at `/t/{slug}/…`: Clerk, and [TenantAccess] before anything (the organisation and its active member are in [tenantRoutes]'s
 * [tenantContext]). In [adminOnly] only admins get in. Only there when Clerk is turned on.
 */
fun Route.tenantRoutes(core: CoreServices, build: Route.() -> Unit) =
    clerkRoutes(core) {
        route("/t/{slug}") {
            install(TenantAccess) { this.core = core }
            build()
        }.refuses(HttpStatusCode.Forbidden, "The organisation can't be used, or the caller isn't allowed to do this")
    }

/** What only an admin of the organisation can do, in [tenantRoutes]. */
fun Route.adminOnly(build: Route.() -> Unit): Route {
    val admin = createChild(TransparentSelector("admin only"))
    admin.install(AdminOnlyAccess)
    admin.build()
    return admin
}
