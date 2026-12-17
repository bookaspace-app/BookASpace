package app.bookaspace.fbs.http

import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.requestvalidation.RequestValidation
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.route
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

inline fun <reified R : Any> Route.patchJson(path: String, validator: Validator<R>? = null, crossinline body: suspend RoutingContext.(R) -> Unit): Route =
    jsonRoute(HttpMethod.Patch, path, validator, body)

/** The value of a route placeholder that is an ID: a 400 for the one that isn't. */
fun ApplicationCall.uuid(name: String): UUID =
    parameters[name]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ?: throw Invalid(listOf(ValidationFailure(name, "'$name' is not a valid ID.")))
