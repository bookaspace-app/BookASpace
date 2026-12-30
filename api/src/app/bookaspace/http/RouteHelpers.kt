@file:OptIn(ExperimentalKtorApi::class)

package app.bookaspace.http

import app.bookaspace.openapi.refuses
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.jsonSchema
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.requestvalidation.RequestValidation
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.route
import io.ktor.utils.io.ExperimentalKtorApi
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * An endpoint that takes a JSON request: the body is read as [R] (a 400 if it is not what the class says, a 415 if it is not JSON), checked with [rules]
 * (a 400 with each failure as an error) and then given to [body]. Route values are read with [uuid] and the like, the query with `call.request.queryParameters`.
 *
 * ```
 * postJson<CreateUnit>("/units", nameRules) { request -> ... call.respond(HttpStatusCode.Created, UnitResponse(...)) }.responds<UnitResponse>(HttpStatusCode.Created)
 * ```
 *
 * The OpenAPI document has the request and the 400 from here, and what is answered from `responds`.
 */
inline fun <reified R : Any> Route.jsonRoute(method: HttpMethod, path: String, noinline rules: Rules<R>?, crossinline body: suspend RoutingContext.(R) -> Unit): Route =
    route(path, method) {
        if (rules != null) install(RequestValidation) { validateWith<R>(rules) }
        handle { body(call.receive<R>()) }
    }.describe {
        requestBody {
            required = true
            schema = jsonSchema<R>()
        }
    }.refuses(HttpStatusCode.BadRequest, "What is wrong with the request")

inline fun <reified R : Any> Route.postJson(path: String, noinline rules: Rules<R>? = null, crossinline body: suspend RoutingContext.(R) -> Unit): Route =
    jsonRoute(HttpMethod.Post, path, rules, body)

inline fun <reified R : Any> Route.putJson(path: String, noinline rules: Rules<R>? = null, crossinline body: suspend RoutingContext.(R) -> Unit): Route =
    jsonRoute(HttpMethod.Put, path, rules, body)

/** The value of a route placeholder that is an ID: a 400 for the one that isn't. */
fun ApplicationCall.uuid(name: String): UUID = parameters[name]?.let { parseUuid(name, it) } ?: throw invalidId(name)

/** A query parameter that is an ID: null if it is not there, a 400 if it is not one. */
fun ApplicationCall.queryUuid(name: String): UUID? = request.queryParameters[name]?.let { parseUuid(name, it) }

/** A query parameter that is a date and time with an offset: null if it is not there, a 400 with [message] if it is not one. */
fun ApplicationCall.queryTime(name: String, message: String = "'$name' is not a valid date and time."): OffsetDateTime? =
    request.queryParameters[name]?.let {
        try {
            OffsetDateTime.parse(it)
        } catch (_: DateTimeParseException) {
            throw Invalid(name, message)
        }
    }

private fun parseUuid(name: String, text: String): UUID = runCatching { UUID.fromString(text) }.getOrNull() ?: throw invalidId(name)

private fun invalidId(name: String) = Invalid(name, "'$name' is not a valid ID.")
