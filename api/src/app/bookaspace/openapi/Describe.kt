@file:OptIn(ExperimentalKtorApi::class)

package app.bookaspace.openapi

import app.bookaspace.http.Problem
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.jsonSchema
import io.ktor.server.routing.Route
import io.ktor.server.routing.openapi.describe
import io.ktor.utils.io.ExperimentalKtorApi

/*
 * What the OpenAPI document can't tell from the code by itself. Ktor's compiler plugin reads the routes and what is in them (`call.respond`, `call.receive`, the
 * parameters), but not what is in the body of `postJson` and `putJson`, nor what is thrown or answered by a plugin. What is said about a route is said about every
 * route inside it as well.
 *
 * These have a block body and not `= describe { }`, as the plugin would take the comment above the function for the summary of every route it is used on.
 */

/** What a route answers when it did what was asked. Only `postJson` and `putJson` need it: the plugin reads it from the code of `get`, `post` and `delete`. */
inline fun <reified T : Any> Route.responds(status: HttpStatusCode = HttpStatusCode.OK): Route {
    return describe {
        responses { status { schema = jsonSchema<T>() } }
    }
}

/** As [responds], for an answer with no body. */
fun Route.respondsNoContent(): Route {
    return describe {
        responses { HttpStatusCode.NoContent {} }
    }
}

/** That a request can be refused with [status], and the problem details that say why. */
fun Route.refuses(status: HttpStatusCode, why: String): Route {
    return describe {
        responses {
            status {
                description = why
                ContentType.Application.ProblemJson { schema = jsonSchema<Problem>() }
            }
        }
    }
}

/** That the answer to somebody who isn't signed in is a 401, which has no body. */
fun Route.needsSignIn(): Route {
    return describe {
        responses { HttpStatusCode.Unauthorized { description = "Not signed in" } }
    }
}

/** A parameter of the query, which is text that is read as a [T]. */
inline fun <reified T : Any> Route.query(name: String, about: String, required: Boolean = false): Route {
    return describe {
        parameters {
            query(name) {
                description = about
                this.required = required
                schema = jsonSchema<T>()
            }
        }
    }
}

/** The name of the operation, for a route whose name isn't the one its address gives (see `operationId` in `ApiReference.kt`). The web app's hooks are named after it. */
fun Route.named(operationId: String): Route {
    return describe { this.operationId = operationId }
}
