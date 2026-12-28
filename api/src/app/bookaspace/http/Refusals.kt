package app.bookaspace.http

/**
 * Something an endpoint refuses to do, which is answered as a [Problem] with the code the web app looks at:
 *
 * ```
 * throw Refusal(409, "team-exists", "There is a team with that name already.", field = "name")
 * ```
 *
 * [field] is the property of the request that is at fault; without one the error is a general one. `StatusPages` makes the answer, so an endpoint only throws.
 */
class Refusal(val status: Int, val code: String, val detail: String, val field: String? = null) : RuntimeException(detail)

/** What is wrong with a request, as an [errors] entry for each. Several things can be wrong at once: `throw Invalid(...)`. */
class Invalid(val errors: List<ProblemError>, val status: Int = 400) : RuntimeException(errors.joinToString("; ")) {
    constructor(name: String, reason: String, code: String? = null, status: Int = 400) : this(listOf(ProblemError(name, reason, code)), status)
}
