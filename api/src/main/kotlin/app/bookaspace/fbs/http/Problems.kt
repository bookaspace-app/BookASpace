package app.bookaspace.fbs.http

import app.bookaspace.fbs.json.ApiJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One thing that is wrong with a request: which property (its name as the JSON has it, so `name`, or `slots[0].facilityName`), what to tell
 * whoever sent it, and a code that says which it is more exactly than the words do: the web app looks at the code (`slug-taken`), and the
 * validators give FluentValidation's (`NotEmptyValidator`).
 */
class ValidationFailure(val property: String, val message: String, val code: String? = null) {
    override fun toString(): String = "$property: $message${code?.let { " ($it)" } ?: ""}"

    /** For RequestValidation's list of reasons, which are text: [decode] takes it apart again. */
    fun encode(): String = listOf(property, code.orEmpty(), message).joinToString(SEPARATOR)

    companion object {
        private const val SEPARATOR = "\u0000"

        fun decode(reason: String): ValidationFailure {
            val parts = reason.split(SEPARATOR, limit = 3)
            return if (parts.size == 3) ValidationFailure(parts[0], parts[2], parts[1].ifEmpty { null }) else ValidationFailure(GENERAL_ERRORS, reason)
        }
    }
}

/** The property name FastEndpoints gives an error that is not about a property, as `AddError("...")` does. */
const val GENERAL_ERRORS = "generalErrors"

/**
 * The problem details FastEndpoints answered with (`Errors.UseProblemDetails` with `IndicateErrorCode`): content type
 * `application/problem+json; charset=utf-8`, and
 *
 * ```
 * {"type":"https://www.rfc-editor.org/rfc/rfc7231#section-6.5.1","title":"Bad Request","status":400,"instance":"/Tenants","traceId":"0HNQQAO3SV51J:00000001",
 *  "detail":"…only when there is just one error…","errors":[{"name":"slug","reason":"That address is taken.","code":"slug-taken"}]}
 * ```
 *
 * The type and title go with the status (a 409 is `Conflict`, with its own link), the way FastEndpoints has them. (The OpenAPI document says the title
 * is "One or more validation errors occurred."; that is only the default shown in it, and is never what is sent.)
 */
object ProblemDetails {
    const val CONTENT_TYPE = "application/problem+json; charset=utf-8"

    private val byStatus: Map<Int, Pair<String, String>> = mapOf(
        400 to ("Bad Request" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.1"),
        401 to ("Unauthorized" to "https://www.rfc-editor.org/rfc/rfc7235#section-3.1"),
        402 to ("Payment Required" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.2"),
        403 to ("Forbidden" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.3"),
        404 to ("Not Found" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.4"),
        405 to ("Method Not Allowed" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.5"),
        406 to ("Not Acceptable" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.6"),
        407 to ("Proxy Authentication Required" to "https://www.rfc-editor.org/rfc/rfc7235#section-3.2"),
        408 to ("Request Timeout" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.7"),
        409 to ("Conflict" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.8"),
        410 to ("Gone" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.9"),
        411 to ("Length Required" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.10"),
        412 to ("Precondition Failed" to "https://www.rfc-editor.org/rfc/rfc7232#section-4.2"),
        413 to ("Payload Too Large" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.11"),
        414 to ("URI Too Long" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.12"),
        415 to ("Unsupported Media Type" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.13"),
        416 to ("Range Not Satisfiable" to "https://www.rfc-editor.org/rfc/rfc7233#section-4.4"),
        417 to ("Expectation Failed" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.14"),
        418 to ("I'm a Teapot" to "https://datatracker.ietf.org/doc/html/rfc2324#section-2.3.2"),
        421 to ("Misdirected Request" to "https://www.rfc-editor.org/rfc/rfc7540#section-9.1.2"),
        422 to ("Unprocessable Entity" to "https://www.rfc-editor.org/rfc/rfc4918#section-11.2"),
        423 to ("Locked" to "https://www.rfc-editor.org/rfc/rfc4918#section-11.3"),
        424 to ("Failed Dependency" to "https://www.rfc-editor.org/rfc/rfc4918#section-11.4"),
        425 to ("Too Early" to "https://www.rfc-editor.org/rfc/rfc8470#section-5.2"),
        426 to ("Upgrade Required" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.15"),
        428 to ("Precondition Required" to "https://www.rfc-editor.org/rfc/rfc6585#section-3"),
        429 to ("Too Many Requests" to "https://www.rfc-editor.org/rfc/rfc6585#section-4"),
        431 to ("Request Header Fields Too Large" to "https://www.rfc-editor.org/rfc/rfc6585#section-5"),
        451 to ("Unavailable For Legal Reasons" to "https://www.rfc-editor.org/rfc/rfc7725#section-3"),
        500 to ("Internal Server Error" to "https://www.rfc-editor.org/rfc/rfc7231#section-6.6.1"),
    )

    /** The body, as the string to send. */
    fun body(failures: List<ValidationFailure>, status: Int, instance: String, traceId: String): String {
        val (title, type) = byStatus[status]?.let { it.first to it.second } ?: ("One or more errors occurred." to "https://www.rfc-editor.org/rfc/rfc7231#section-6.5.1")
        val fields = LinkedHashMap<String, JsonElement>()
        fields["type"] = JsonPrimitive(type)
        fields["title"] = JsonPrimitive(title)
        fields["status"] = JsonPrimitive(status)
        fields["instance"] = JsonPrimitive(instance)
        fields["traceId"] = JsonPrimitive(traceId)
        // With only one thing wrong, it is said again as the detail
        if (failures.size == 1) fields["detail"] = JsonPrimitive(failures[0].message)
        fields["errors"] = JsonArray(
            failures.map { f ->
                val error = LinkedHashMap<String, JsonElement>()
                error["name"] = JsonPrimitive(f.property)
                error["reason"] = JsonPrimitive(f.message)
                if (f.code != null) error["code"] = JsonPrimitive(f.code)
                JsonObject(error)
            },
        )
        return ApiJson.encode(JsonObject(fields))
    }
}

/**
 * The refusal that says why, in a form that is not the validation errors', and that has `code`: so whoever reads it can tell "you are not allowed
 * to do this" from a session that has run out (a 403 with nothing in it). See `Tenancy.Problem` in the C#.
 * `{"title":"Admins only","status":403,"detail":"Only an admin can do this.","code":"admin-only"}`, content type `application/problem+json`.
 */
object Problem {
    const val CONTENT_TYPE = "application/problem+json"

    fun body(status: Int, title: String, detail: String, code: String): String =
        ApiJson.encode(
            JsonObject(
                linkedMapOf(
                    "title" to JsonPrimitive(title),
                    "status" to JsonPrimitive(status),
                    "detail" to JsonPrimitive(detail),
                    "code" to JsonPrimitive(code),
                ),
            ),
        )
}
