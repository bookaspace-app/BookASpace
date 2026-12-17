package app.bookaspace.fbs.http

import app.bookaspace.fbs.json.ApiJson
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.path
import io.ktor.server.response.respondBytes
import io.ktor.server.plugins.callid.callId

/**
 * Something an endpoint refuses to do, which is answered as problem details with the code the web app looks at:
 *
 * ```
 * throw Refusal(409, "unit-exists", "There is a unit with that name already.", field = "name")
 * ```
 *
 * [field] is the property of the request that is at fault; without one the error is a general one. [StatusPages][installProblems] makes the answer, so an endpoint
 * only throws.
 */
class Refusal(val status: Int, val code: String, val detail: String, val field: String? = null) : RuntimeException(detail)

/** Answers with problem details for [failures]: `{ "type", "title", "status", "instance", "traceId", "detail"?, "errors": [{ "name", "reason", "code" }] }`. */
suspend fun ApplicationCall.respondProblemDetails(status: Int, failures: List<ValidationFailure>) =
    respondBytes(
        ProblemDetails.body(failures, status, request.path(), callId ?: "").toByteArray(Charsets.UTF_8),
        ContentType.parse(ProblemDetails.CONTENT_TYPE),
        HttpStatusCode.fromValue(status),
    )

/** Answers with the refusal that has a code and no list of errors: `{ "title", "status", "detail", "code" }` (admins only, an organisation that waits for approval). */
suspend fun ApplicationCall.respondProblem(status: Int, title: String, detail: String, code: String) =
    respondBytes(Problem.body(status, title, detail, code).toByteArray(Charsets.UTF_8), ContentType.parse(Problem.CONTENT_TYPE), HttpStatusCode.fromValue(status))

/** The answer for what is wrong with a request, which is a [ValidationFailure] for each. Several things can be wrong at once: `throw Invalid(...)`. */
class Invalid(val failures: List<ValidationFailure>, val status: Int = 400) : RuntimeException(failures.joinToString("; "))
