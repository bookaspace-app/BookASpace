package app.bookaspace.fbs.http

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.auth.AuthResult
import app.bookaspace.fbs.auth.AuthScheme
import app.bookaspace.fbs.json.ApiJson
import app.bookaspace.fbs.json.RequestBinder
import io.ktor.http.ContentType
import io.ktor.http.decodeURLPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.header
import java.util.concurrent.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer
import org.slf4j.LoggerFactory

/**
 * Who may call an endpoint, which is what `AllowAnonymous()`, the default policy and `AuthSchemes("Clerk")` were:
 *
 * - [Anonymous]: anyone. Whoever the default scheme knows is still known (the principal is there), and nobody is refused.
 * - [Default]: somebody signed in with the default scheme, which is the cookie (or whatever the tests put in its place). A 401 if nobody is.
 * - [Clerk]: somebody with a Clerk session token, and nothing else counts. A 401 with `WWW-Authenticate` if nobody is.
 */
enum class Access { Anonymous, Default, Clerk }

/**
 * Runs before the endpoint's request is bound and checked (so a stranger is told 404 whatever they sent), once who is making the request is known.
 * It answers the request itself to stop it, and then returns false.
 */
fun interface PreProcessor {
    /** Returns true to go on to the endpoint, false if the request has been answered. */
    suspend fun process(scope: RequestScope): Boolean
}

/**
 * What limits how often something can be done, as the C# rate limiter did (`RequireRateLimiting(policy)`): asked once for each request
 * of an endpoint that names a policy, after it is known who is making it. The Platform slice provides it.
 */
fun interface RateLimiter {
    /** Returns true if the request can go on. If not, the answer (429) has been sent. */
    suspend fun admit(policy: String, scope: RequestScope): Boolean

    companion object {
        /** Everything is allowed. */
        val None = RateLimiter { _, _ -> true }
    }
}

/**
 * Runs around everything, outside the router, as ASP.NET's middleware did: it can answer the request itself (the read-only mode's 503), or
 * add to what is answered (a header) by calling [next].
 */
fun interface Middleware {
    suspend fun handle(call: ApplicationCall, next: suspend () -> Unit)
}

/** An endpoint, as the router has it. */
class Route internal constructor(
    val method: String,
    val pattern: String,
    internal val segments: List<Segment>,
    val access: Access,
    val requiredClaim: String?,
    val preProcessors: List<PreProcessor>,
    val policy: String?,
    /** Whether the body is read: a `POST`, `PUT` or `PATCH` with a request class. Its content type has to be JSON. */
    internal val readsBody: Boolean,
    internal val invoke: suspend (RequestScope) -> Unit,
) {
    internal sealed interface Segment {
        data class Literal(val text: String) : Segment

        /** [guid]: the `{name:guid}` route constraint, which a segment that isn't a GUID does not match. */
        data class Parameter(val name: String, val guid: Boolean = false) : Segment
    }

    internal val literals: Int = segments.count { it is Segment.Literal }

    override fun toString(): String = "$method $pattern"
}

/**
 * Where a slice says what it serves. Routes are written in groups, by who may call them:
 *
 * ```
 * override fun routes(r: Routes) {
 *     r.anonymous { post<Request>("/Auth/Login", validator) { ... } }        // AllowAnonymous()
 *     r.cookie(claim = "Phone") { get("/Booking") { ... } }                   // the default policy and Claims("Phone")
 *     r.clerk { get("/Me") { ... } }                                          // AuthSchemes("Clerk"); only there when Clerk is turned on
 *     r.tenant { get("/Units") { ... }; admin { post<Request>("/Units") { ... } } }   // /t/{slug}/Units: Clerk, ResolveTenant, (RequireAdmin)
 * }
 * ```
 *
 * A path is as it was in the C#, with `{placeholders}`. Literal parts match in any case. The method of the group is the method of the endpoint.
 */
class Routes internal constructor(internal val core: CoreServices) {
    internal val all = mutableListOf<Route>()

    /** Whether Clerk is turned on. What is in [clerk] and [tenant] is only registered when it is (`[RequiresClerk]`). */
    val clerkEnabled: Boolean get() = core.clerkScheme != null

    fun anonymous(block: RouteScope.() -> Unit) = RouteScope(this, Access.Anonymous, null, "", emptyList()).block()

    /** Somebody signed in with the default scheme, who has the claim [claim] if there is one asked for (`Claims("Phone")`; one without it is refused with 403). */
    fun cookie(claim: String? = null, block: RouteScope.() -> Unit) = RouteScope(this, Access.Default, claim, "", emptyList()).block()

    /** For people signed in with Clerk. Not registered if Clerk is off. */
    fun clerk(block: RouteScope.() -> Unit) {
        if (clerkEnabled) RouteScope(this, Access.Clerk, null, "", emptyList()).block()
    }

    /**
     * The endpoints of an organisation, at `/t/{slug}/…`: Clerk, and `ResolveTenant` before anything (the organisation, and its active member, are in
     * [EndpointContext.tenantContext]). In [TenantScope.admin] `RequireAdmin` follows it. Not registered if Clerk is off.
     */
    fun tenant(block: TenantScope.() -> Unit) {
        if (clerkEnabled) TenantScope(this, listOf(core.resolveTenant)).block()
    }
}

/** The endpoints of a group. */
open class RouteScope internal constructor(
    internal val routes: Routes,
    private val access: Access,
    private val requiredClaim: String?,
    private val prefix: String,
    private val preProcessors: List<PreProcessor>,
) {
    /** A path under [prefix] with its own pre-processors added after those of the group, for a few endpoints of it. */
    fun with(vararg more: PreProcessor, block: RouteScope.() -> Unit) = RouteScope(routes, access, requiredClaim, prefix, preProcessors + more).block()

    // Endpoints without a request class

    fun get(path: String, policy: String? = null, handler: suspend EndpointContext<NoRequest>.() -> Unit) = add("GET", path, policy, handler)

    fun post(path: String, policy: String? = null, handler: suspend EndpointContext<NoRequest>.() -> Unit) = add("POST", path, policy, handler)

    fun put(path: String, policy: String? = null, handler: suspend EndpointContext<NoRequest>.() -> Unit) = add("PUT", path, policy, handler)

    fun delete(path: String, policy: String? = null, handler: suspend EndpointContext<NoRequest>.() -> Unit) = add("DELETE", path, policy, handler)

    // Endpoints with one

    inline fun <reified R : Any> get(path: String, validator: Validator<R>? = null, policy: String? = null, noinline handler: suspend EndpointContext<R>.() -> Unit) =
        add("GET", path, serializer<R>(), validator, policy, handler)

    inline fun <reified R : Any> post(path: String, validator: Validator<R>? = null, policy: String? = null, noinline handler: suspend EndpointContext<R>.() -> Unit) =
        add("POST", path, serializer<R>(), validator, policy, handler)

    inline fun <reified R : Any> put(path: String, validator: Validator<R>? = null, policy: String? = null, noinline handler: suspend EndpointContext<R>.() -> Unit) =
        add("PUT", path, serializer<R>(), validator, policy, handler)

    inline fun <reified R : Any> delete(path: String, validator: Validator<R>? = null, policy: String? = null, noinline handler: suspend EndpointContext<R>.() -> Unit) =
        add("DELETE", path, serializer<R>(), validator, policy, handler)

    /** For an endpoint that doesn't take what [get] and the others take: an `Endpoint<Request>` that is bound in some other way. */
    fun <R : Any> add(
        method: String,
        path: String,
        serializer: KSerializer<R>,
        validator: Validator<R>?,
        policy: String?,
        handler: suspend EndpointContext<R>.() -> Unit,
    ) {
        val readsBody = method == "POST" || method == "PUT" || method == "PATCH"
        register(method, path, policy, readsBody) { scope ->
            val request = Binding.bind(scope, serializer, validator, readsBody) ?: return@register
            EndpointContext(scope, request).handler()
        }
    }

    private fun add(method: String, path: String, policy: String?, handler: suspend EndpointContext<NoRequest>.() -> Unit) {
        register(method, path, policy, false) { scope -> EndpointContext(scope, NoRequest).handler() }
    }

    private fun register(method: String, path: String, policy: String?, readsBody: Boolean, invoke: suspend (RequestScope) -> Unit) {
        val full = prefix + path
        val segments = full.split('/').filter { it.isNotEmpty() }.map {
            if (it.startsWith("{") && it.endsWith("}")) {
                val inner = it.substring(1, it.length - 1)
                if (inner.endsWith(":guid")) Route.Segment.Parameter(inner.removeSuffix(":guid"), guid = true) else Route.Segment.Parameter(inner)
            } else {
                Route.Segment.Literal(it)
            }
        }
        routes.all += Route(method, full, segments, access, requiredClaim, preProcessors, policy, readsBody, invoke)
    }
}

/** The endpoints of an organisation. */
class TenantScope internal constructor(routes: Routes, preProcessors: List<PreProcessor>) :
    RouteScope(routes, Access.Clerk, null, "/t/{slug}", preProcessors) {
    /** What only an admin of the organisation can do (`RequireAdmin`, after `ResolveTenant`): anybody else is told 403 `admin-only`. */
    fun admin(block: RouteScope.() -> Unit) = with(routes.core.requireAdmin, block = block)
}

/** Binds a request from its body, route and query, and checks it, in that order, as FastEndpoints did. */
internal object Binding {
    private val bodyTypes = setOf("json", "text/json")

    /** Whether a content type is JSON: `application/json`, `text/json` or `application/….+json`. */
    fun isJson(contentType: ContentType?): Boolean {
        contentType ?: return false
        val subtype = contentType.contentSubtype.lowercase()
        return (contentType.contentType.equals("application", true) && (subtype == "json" || subtype.endsWith("+json"))) ||
            (contentType.contentType.equals("text", true) && subtype == "json")
    }

    /** The request, or null if it was refused (the answer has been sent). */
    suspend fun <R : Any> bind(scope: RequestScope, serializer: KSerializer<R>, validator: Validator<R>?, readsBody: Boolean): R? {
        val call = scope.call
        val descriptor = serializer.descriptor
        val merged = LinkedHashMap<String, JsonElement>()
        val errors = mutableListOf<BindingFailure>()
        var outOfRange = emptyMap<String, String>()

        // Without a JSON content type there is no body to read: only the route and the query are bound, as FastEndpoints does
        if (readsBody && isJson(call.request.headers["Content-Type"]?.let { runCatching { ContentType.parse(it) }.getOrNull() })) {
            val bytes = call.receive<ByteArray>()
            val bound = RequestBinder.bindBody(descriptor, bytes)
            bound.element?.let { merged.putAll(it) }
            bound.errors.forEach { errors += BindingFailure(it.name, it.reason) }
            outOfRange = bound.outOfRange.associate { it.name to it.value }
        }

        val routeErrors = mutableListOf<app.bookaspace.fbs.json.BindingError>()
        RequestBinder.bindText(descriptor, scope.routeValues.mapValues { listOf(it.value) }, merged, routeErrors)
        val query = call.request.queryParameters.entries().associate { it.key to it.value }
        RequestBinder.bindText(descriptor, query, merged, routeErrors)
        routeErrors.forEach { errors += BindingFailure(it.name, it.reason) }

        if (errors.isNotEmpty()) {
            scope.sendProblemDetails(errors.map { ValidationFailure(it.name, it.reason) }, 400)
            return null
        }

        val request =
            try {
                ApiJson.reader.decodeFromJsonElement(serializer, JsonObject(merged))
            } catch (e: SerializationException) {
                scope.sendProblemDetails(listOf(ValidationFailure(RequestBinder.SERIALIZER_ERRORS, e.message ?: "The request could not be read.")), 400)
                return null
            }

        if (validator != null) {
            val failures = validator.validate(request, outOfRange)
            if (failures.isNotEmpty()) {
                scope.sendProblemDetails(failures, 400)
                return null
            }
        }

        return request
    }

    private class BindingFailure(val name: String, val reason: String)
}

/**
 * Finds the endpoint for a request, makes sure it may be called, and calls it: the order is the one of the C# app.
 *
 * 1. Nothing matches the path: 404, nothing in the body. The path matches and the method doesn't: 405 with `Allow`.
 * 2. A `POST`, `PUT` or `PATCH` that has a request class and says its content isn't JSON: 415, before anything else is looked at.
 * 3. Who is making the request, by the scheme of the endpoint: a 401 (or 403 for a claim it has to have) if that isn't good enough.
 * 4. The endpoint's rate limit policy.
 * 5. Its pre-processors, in order (`ResolveTenant`, `RequireAdmin`).
 * 6. The request is bound (a 400 for what can't be) and checked (a 400 for what is wrong).
 * 7. The endpoint. If it sent nothing, that is a 204.
 *
 * An exception that gets out of the endpoint is a 500 with nothing in the body, and is logged.
 */
class Router internal constructor(private val core: CoreServices, routes: List<Route>) {
    private val log = LoggerFactory.getLogger(Router::class.java)

    // The ones with the most literal parts first, so that /Claims/{slug}/Start is not taken for something with a placeholder in its place
    private val routes: List<Route> = routes.sortedByDescending { it.literals }

    suspend fun handle(call: ApplicationCall) {
        val path = call.request.path()
        val segments = split(path)
        val method = call.request.local.method.value.uppercase()

        var allowed: MutableSet<String>? = null
        var found: Route? = null
        var values: Map<String, String> = emptyMap()
        for (route in routes) {
            val matched = match(route, segments) ?: continue
            if (route.method == method) {
                found = route
                values = matched
                break
            }
            (allowed ?: sortedSetOf<String>().also { allowed = it }) += route.method
        }

        val scope = RequestScope(call, core, null)
        if (found == null) {
            val methods = allowed
            if (methods != null) call.response.header("Allow", methods.joinToString(", "))
            scope.sendStatus(if (methods != null) 405 else 404)
            return
        }

        scope.routeValues = values
        try {
            run(found, scope)
            if (!scope.responded) scope.sendStatus(204)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.error("Unhandled exception in {} {}", method, path, e)
            if (!scope.responded) scope.sendStatus(500)
        }
    }

    private suspend fun run(route: Route, scope: RequestScope) {
        val call = scope.call
        val contentType = call.request.headers["Content-Type"]?.let { runCatching { ContentType.parse(it) }.getOrNull() }
        // A request with no Content-Type has no body to refuse (the C# API answered 415 only to one that says it is not JSON)
        if (route.readsBody && contentType != null && !Binding.isJson(contentType)) {
            scope.sendStatus(415)
            return
        }

        if (!authenticate(route, scope)) return
        route.policy?.let { if (!core.rateLimiter.admit(it, scope)) return }
        for (pre in route.preProcessors) {
            if (!pre.process(scope) || scope.responded) return
        }

        route.invoke(scope)
    }

    private suspend fun authenticate(route: Route, scope: RequestScope): Boolean {
        val call = scope.call
        val scheme: AuthScheme =
            if (route.access == Access.Clerk) core.clerkScheme ?: run { scope.sendStatus(404); return false } else core.defaultScheme
        val result = scheme.authenticate(call)
        when (result) {
            is AuthResult.Success -> {
                scope.principal = result.principal
                result.renewal?.invoke(call)
            }
            else -> {
                if (route.access != Access.Anonymous) {
                    scope.responded = true
                    scheme.challenge(call, result as? AuthResult.Failure)
                    return false
                }
            }
        }

        val claim = route.requiredClaim
        if (route.access != Access.Anonymous && claim != null && scope.principal?.hasClaim(claim) != true) {
            scope.responded = true
            scheme.forbid(call)
            return false
        }

        return true
    }

    private fun split(path: String): List<String>? {
        if (!path.startsWith("/")) return null
        val trimmed = if (path.length > 1 && path.endsWith("/")) path.dropLast(1) else path
        return trimmed.split('/').drop(1).map { it.decodeURLPart() }
    }

    private val GUID = Regex("[0-9a-fA-F]{8}-?([0-9a-fA-F]{4}-?){3}[0-9a-fA-F]{12}")

    private fun match(route: Route, segments: List<String>?): Map<String, String>? {
        segments ?: return null
        if (route.segments.size != segments.size) return null
        var values: MutableMap<String, String>? = null
        for (i in segments.indices) {
            when (val part = route.segments[i]) {
                is Route.Segment.Literal -> if (!part.text.equals(segments[i], ignoreCase = true)) return null
                is Route.Segment.Parameter -> {
                    if (segments[i].isEmpty()) return null
                    if (part.guid && !GUID.matches(segments[i])) return null
                    (values ?: HashMap<String, String>().also { values = it })[part.name] = segments[i]
                }
            }
        }

        return values ?: emptyMap()
    }
}
