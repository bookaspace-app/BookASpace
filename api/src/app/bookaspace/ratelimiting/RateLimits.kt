package app.bookaspace.ratelimiting

import app.bookaspace.app.CoreServices
import app.bookaspace.auth.Principal
import app.bookaspace.http.RateLimitPolicies
import app.bookaspace.openapi.refuses
import app.bookaspace.telemetry.tags
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.principal
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.RateLimiter
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.header
import io.ktor.server.routing.Route
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * The rate limits, as Ktor's `RateLimit`: one limiter for each policy in [LIMITS] (the names of [RateLimitPolicies]), and everything allowed when
 * `RATE_LIMITS_ENABLED` is false. Each is counted for each person (their account, from their session
 * token, or failing that the address they are at: everyone at one address is not the same person, as a whole team can share one) or, for the webhook policy, for
 * each address. A request over the limit is a 429 with `Retry-After` (the whole window) and the problem details with the code `rate-limited` (see `installProblems`),
 * and is counted in `bookaspace.rate_limit.rejections` by policy.
 *
 * A route is limited with `limited(RateLimitPolicies.EXPORT) { ... }`, inside the routes that authenticate, so the limit is for the person authentication found.
 */
fun Application.installRateLimits(core: CoreServices) {
    install(RateLimit) {
        for ((policy, limit) in LIMITS) {
            register(RateLimitName(policy)) {
                val (permits, window) = limit
                if (core.settings.rateLimits) rateLimiter(permits, window) else rateLimiter { _, _ -> RateLimiter.Unlimited }
                requestKey { call ->
                    if (policy == RateLimitPolicies.WEBHOOK) call.request.origin.remoteAddress
                    else call.principal<Principal>()?.claim("sub")?.takeIf { it.isNotEmpty() }?.let { "user:$it" } ?: "ip:${call.request.origin.remoteAddress}"
                }
                modifyResponse { call, state ->
                    if (state is RateLimiter.State.Exhausted) {
                        call.response.header(HttpHeaders.RetryAfter, window.inWholeSeconds.toString())
                        core.metrics.rateLimitRejections.add(1, tags("policy" to policy))
                    }
                }
            }
        }
    }
}

/** How many requests each policy allows in how long. */
private val LIMITS: Map<String, Pair<Int, Duration>> =
    mapOf(
        RateLimitPolicies.CREATE_ORGANIZATION to (10 to 1.hours),
        RateLimitPolicies.JOIN to (30 to 10.minutes),
        RateLimitPolicies.LINK_TELEGRAM to (20 to 10.minutes),
        RateLimitPolicies.WEBHOOK to (120 to 1.minutes),
        RateLimitPolicies.EXPORT to (5 to 10.minutes),
    )

/** What is limited by the policy [policy] (one of [RateLimitPolicies]) in [build]. */
fun Route.limited(policy: String, build: Route.() -> Unit): Route {
    val limited = rateLimit(RateLimitName(policy), build)
    return limited.refuses(HttpStatusCode.TooManyRequests, "Asked too often: `Retry-After` says when to try again")
}
