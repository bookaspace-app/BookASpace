package app.bookaspace.http

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.JsonSchema
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.respondText
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One thing that is wrong with a request: which property (its name as the JSON has it, so `name`, or `slots[0].facilityName`), what to tell whoever sent it, and
 * a code that says which it is more exactly than the words do (`slug-taken`), which the web app looks at.
 */
@Serializable
class ProblemError(val name: String, val reason: String, val code: String? = null) {
    override fun toString(): String = "$name: $reason${code?.let { " ($it)" } ?: ""}"
}

/** The property name of an error that is not about a property. */
const val GENERAL_ERRORS = "generalErrors"

/**
 * The body of every refusal, sent as `application/problem+json`:
 *
 * ```
 * {"title":"Bad Request","status":400,"detail":"…","code":"slug-taken","traceId":"…","errors":[{"name":"slug","reason":"…","code":"slug-taken"}]}
 * ```
 *
 * With one error, [detail] and [code] say it again at the top, which is where the web app looks for a refusal that is not about a property.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonSchema.Required("title", "status", "errors")
class Problem(
    val title: String,
    val status: Int,
    val detail: String? = null,
    val code: String? = null,
    val traceId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val errors: List<ProblemError> = emptyList(),
)

private val problemJson = Json { encodeDefaults = true; explicitNulls = false }

/** Answers with [errors], which are the reasons a request was refused. */
suspend fun ApplicationCall.respondProblem(status: Int, errors: List<ProblemError>) {
    val single = errors.singleOrNull()
    respondProblem(Problem(HttpStatusCode.fromValue(status).description, status, single?.reason, single?.code, callId, errors))
}

/** Answers with a refusal that has a code and no property: `{ "title", "status", "detail", "code" }`. */
suspend fun ApplicationCall.respondProblem(status: Int, title: String, detail: String, code: String) =
    respondProblem(Problem(title, status, detail, code, callId))

suspend fun ApplicationCall.respondProblem(problem: Problem) =
    respondText(problemJson.encodeToString(Problem.serializer(), problem), ContentType.Application.ProblemJson, HttpStatusCode.fromValue(problem.status))
