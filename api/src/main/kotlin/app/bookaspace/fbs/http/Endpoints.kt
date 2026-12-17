package app.bookaspace.fbs.http

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.auth.Principal
import app.bookaspace.fbs.auth.clerk.LegacyCurrentAccount
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.UserAccount
import app.bookaspace.fbs.json.ApiJson
import app.bookaspace.fbs.tenancy.LegacyTenantContext
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import kotlin.reflect.KProperty1
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer

/** The request class of an endpoint that has none (`EndpointWithoutRequest`): nothing is bound and nothing is validated. */
data object NoRequest

/**
 * What goes with one request from its start to its answer, which an endpoint reaches through its [EndpointContext]: the call, who made it, and what
 * was worked out about it before the endpoint was reached (the account, the organisation and the member of it). Made for the request, and not
 * shared: this is what the scoped services of ASP.NET were.
 */
class RequestScope internal constructor(val call: ApplicationCall, val core: CoreServices, var principal: Principal?) {
    /** A trace id that is in the problem details sent for the request. */
    val traceId: String = TraceIds.next()

    /** Who the request is, as an account, which is made the first time they are seen. Null if they are not signed in with Clerk. */
    val currentAccount: LegacyCurrentAccount by lazy { LegacyCurrentAccount(core.db, core.metrics, core.clock, principal) }

    /** The values of the route's `{placeholders}`, decoded: `slug`, `id`. */
    var routeValues: Map<String, String> = emptyMap()
        internal set

    /** Set by `ResolveTenant`, before an endpoint of an organisation is reached. */
    var tenantContext: LegacyTenantContext? = null

    /** Whether an answer has been sent, which stops what comes after (the endpoint, the next pre-processor) from sending a second. */
    var responded: Boolean = false
        internal set

    private val values = HashMap<Any, Any?>()

    /** A place for a pre-processor or a filter to leave something for the endpoint, by a key it chooses. */
    @Suppress("UNCHECKED_CAST")
    fun <T> remember(key: Any, value: T) {
        values[key] = value
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> recall(key: Any): T? = values[key] as T?

    /** The answers of the C# API are one of these, and each is sent here, so that every answer is made the same way. */
    suspend fun sendProblemDetails(failures: List<ValidationFailure>, status: Int) {
        sendBytes(
            ProblemDetails.body(failures, status, call.request.path(), traceId).toByteArray(Charsets.UTF_8),
            ContentType.parse(ProblemDetails.CONTENT_TYPE),
            status,
        )
    }

    suspend fun sendProblem(status: Int, title: String, detail: String, code: String) {
        sendBytes(Problem.body(status, title, detail, code).toByteArray(Charsets.UTF_8), ContentType.parse(Problem.CONTENT_TYPE), status)
    }

    suspend fun sendBytes(bytes: ByteArray, contentType: ContentType, status: Int) {
        responded = true
        call.respondBytes(bytes, contentType, HttpStatusCode.fromValue(status))
    }

    suspend fun sendStatus(status: Int) {
        responded = true
        call.respond(HttpStatusCode.fromValue(status))
    }
}

/** Where a trace id comes from: not a trace, but the same sort of thing that ASP.NET's `HttpContext.TraceIdentifier` is (`0HNQQAO3SV51J:00000001`). */
object TraceIds {
    private val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUV"
    private val random = java.security.SecureRandom()
    private val counter = java.util.concurrent.atomic.AtomicInteger()

    fun next(): String {
        val connection = CharArray(13) { alphabet[random.nextInt(alphabet.length)] }
        return "0H${String(connection).substring(2)}:" + "%08X".format(counter.incrementAndGet())
    }
}

/**
 * What an endpoint is given to work with, and answers with: the request, bound from the body, the route and the query, and checked, and the
 * methods that send what FastEndpoints' `Send` did.
 *
 * ```
 * post<Request>("/Units", validator) {
 *     val unit = ...
 *     if (taken) { addError(Request::name, "There is a unit with that name already.", "unit-exists"); return sendErrors(409) }
 *     sendResponse(UnitResponse.from(unit), 201)
 * }
 * ```
 *
 * An endpoint that sends nothing has sent `204 No Content`.
 */
class EndpointContext<R : Any> internal constructor(val scope: RequestScope, val req: R) {
    val call: ApplicationCall get() = scope.call

    val core: CoreServices get() = scope.core

    /** Who is making the request, if the scheme of the endpoint knew them. (`User`) */
    val principal: Principal? get() = scope.principal

    /** The organisation, and who in it is making the request, for an endpoint in the organisation's group. */
    val tenantContext: LegacyTenantContext
        get() = scope.tenantContext
            ?: throw IllegalStateException("The organisation is not known yet: this endpoint has to be in the tenant group, which finds it before it runs.")

    val tenant: Tenant get() = tenantContext.tenant

    /** Who is making the request, which is an active member of [tenant]. */
    val member: TenantMember get() = tenantContext.member

    val account: UserAccount get() = tenantContext.account

    /** The account of whoever is signed in with Clerk, or null. (`ICurrentAccount.GetAsync`) */
    suspend fun currentAccount(): UserAccount? = scope.currentAccount.get()

    /** A header of the request, or null. */
    fun header(name: String): String? = call.request.headers[name]

    private val errors = mutableListOf<ValidationFailure>()

    /** Adds something that is wrong, that is not about a property of the request: `AddError("…", "code")`. Sent with [sendErrors]. */
    fun addError(message: String, code: String? = null) {
        errors += ValidationFailure(GENERAL_ERRORS, message, code)
    }

    /** Adds something that is wrong with a property of the request: `AddError(r => r.Slug, "…", "code")`. */
    fun addError(property: KProperty1<R, *>, message: String, code: String? = null) {
        errors += ValidationFailure(property.name, message, code)
    }

    /** Adds something that is wrong with a property, by the name the JSON has for it. */
    fun addError(property: String, message: String, code: String?) {
        errors += ValidationFailure(property, message, code)
    }

    /** The errors added so far. */
    val addedErrors: List<ValidationFailure> get() = errors

    /** Sends the errors that were added as problem details: `Send.ErrorsAsync`. */
    suspend fun sendErrors(status: Int = 400) = scope.sendProblemDetails(errors.toList(), status)

    /** `Send.OkAsync` and `Send.ResponseAsync`: the body, as the API writes JSON. */
    suspend inline fun <reified T> sendResponse(body: T, status: Int = 200) = sendJson(serializer<T>(), body, status)

    suspend inline fun <reified T> sendOk(body: T) = sendJson(serializer<T>(), body, 200)

    suspend fun <T> sendJson(serializer: KSerializer<T>, body: T, status: Int = 200) = sendRawJson(ApiJson.encode(serializer, body), status)

    /** A body that is JSON already. */
    suspend fun sendRawJson(json: String, status: Int = 200) = scope.sendBytes(json.toByteArray(Charsets.UTF_8), JSON, status)

    /** `Send.NoContentAsync` */
    suspend fun sendNoContent() = scope.sendStatus(204)

    /** `Send.NotFoundAsync`: nothing in the body. */
    suspend fun sendNotFound() = scope.sendStatus(404)

    /** `Send.UnauthorizedAsync` */
    suspend fun sendUnauthorized() = scope.sendStatus(401)

    /** `Send.ForbiddenAsync` */
    suspend fun sendForbidden() = scope.sendStatus(403)

    /** A status with nothing in the body: `Send.ResultAsync(TypedResults.StatusCode(n))`. */
    suspend fun sendStatus(status: Int) = scope.sendStatus(status)

    /** `Problem.SendAsync(Response, status, title, detail, code)`: `{"title","status","detail","code"}`, `application/problem+json`. */
    suspend fun sendProblem(status: Int, title: String, detail: String, code: String) = scope.sendProblem(status, title, detail, code)

    /** Something that isn't JSON from the API's own writer (a file, text). */
    suspend fun sendBytes(bytes: ByteArray, contentType: ContentType, status: Int = 200) = scope.sendBytes(bytes, contentType, status)

    /** A header of the response, which has to be set before anything is sent. */
    fun setHeader(name: String, value: String) = call.response.header(name, value)

    companion object {
        val JSON: ContentType = ContentType.parse("application/json; charset=utf-8")
    }
}
