package app.bookaspace.http

import io.ktor.server.plugins.requestvalidation.RequestValidationConfig
import io.ktor.server.plugins.requestvalidation.ValidationResult
import kotlinx.serialization.json.Json

/** The rules of a request class: what is wrong is said with [Problems.check] and the like. */
typealias Rules<R> = Problems.(R) -> Unit

/** Collects what is wrong with a request, so that all of it is told at once. */
class Problems {
    val errors = mutableListOf<ProblemError>()

    /** Says [reason] about [name] unless [ok]. */
    fun check(ok: Boolean, name: String, reason: String, code: String? = null) {
        if (!ok) errors += ProblemError(name, reason, code)
    }

    fun notBlank(name: String, value: String?) = check(!value.isNullOrBlank(), name, "'$name' must not be empty.")

    /** A null passes: it has no length. */
    fun maxLength(name: String, value: String?, max: Int) =
        check(value == null || value.length <= max, name, "'$name' must be $max characters or fewer. You entered ${value?.length} characters.")

    fun between(name: String, value: Int, min: Int, max: Int) = check(value in min..max, name, "'$name' must be between $min and $max. You entered $value.")
}

/** Checks [request] with these rules, for what does not arrive as the body of a route: what is wrong is thrown as [Invalid]. */
fun <R> Rules<R>.require(request: R) {
    val problems = Problems().apply { this@require(this, request) }
    if (problems.errors.isNotEmpty()) throw Invalid(problems.errors)
}

/** Checks every request of class [R] that is received with [rules], so that what is wrong is answered (400) before the endpoint runs. */
inline fun <reified R : Any> RequestValidationConfig.validateWith(crossinline rules: Rules<R>) {
    validate<R> { request ->
        val problems = Problems().apply { rules(request) }
        if (problems.errors.isEmpty()) ValidationResult.Valid else ValidationResult.Invalid(problems.errors.map(::encodeReason))
    }
}

private val reasonJson = Json

@PublishedApi
internal fun encodeReason(error: ProblemError): String = reasonJson.encodeToString(ProblemError.serializer(), error)

internal fun decodeReason(reason: String): ProblemError =
    runCatching { reasonJson.decodeFromString(ProblemError.serializer(), reason) }.getOrElse { ProblemError(GENERAL_ERRORS, reason) }
