package app.bookaspace.http

import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.requestvalidation.RequestValidation
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.route
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * An endpoint that takes a JSON request: the body is read as [R] (a 400 if it is not what the class says, a 415 if it is not JSON), checked with [validator]
 * (a 400 with each failure as an error) and then given to [body]. Route values are read with [uuid] and the like, the query with `call.request.queryParameters`.
 *
 * ```
 * postJson<CreateUnit>("/Units", nameValidator) { request -> ... call.respond(HttpStatusCode.Created, UnitResponse(...)) }
 * ```
 */
inline fun <reified R : Any> Route.jsonRoute(method: HttpMethod, path: String, validator: Validator<R>?, crossinline body: suspend RoutingContext.(R) -> Unit): Route =
    route(path, method) {
        if (validator != null) install(RequestValidation) { validateWith(validator) }
        handle { body(call.receive<R>()) }
    }

inline fun <reified R : Any> Route.postJson(path: String, validator: Validator<R>? = null, crossinline body: suspend RoutingContext.(R) -> Unit): Route =
    jsonRoute(HttpMethod.Post, path, validator, body)

inline fun <reified R : Any> Route.putJson(path: String, validator: Validator<R>? = null, crossinline body: suspend RoutingContext.(R) -> Unit): Route =
    jsonRoute(HttpMethod.Put, path, validator, body)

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
            throw Invalid(listOf(ValidationFailure(name, message)))
        }
    }

private fun parseUuid(name: String, text: String): UUID = runCatching { UUID.fromString(text) }.getOrNull() ?: throw invalidId(name)

private fun invalidId(name: String) = Invalid(listOf(ValidationFailure(name, "'$name' is not a valid ID.")))
