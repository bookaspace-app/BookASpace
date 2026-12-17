package app.bookaspace.fbs.ratelimiting

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.auth.Principal
import app.bookaspace.fbs.http.RateLimitPolicies
import app.bookaspace.fbs.http.clientAddress
import app.bookaspace.fbs.telemetry.tags
import io.ktor.http.HttpHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.principal
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.RateLimiter
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.header
import io.ktor.server.routing.Route
import kotlin.time.Duration.Companion.seconds

/**
 * The rate limits, as Ktor's `RateLimit`: one limiter for each name in [RateLimiting.defaults] (the names of [RateLimitPolicies]), with the limits of `RateLimits`
 * in the configuration over those, and everything allowed when `RateLimits:Enabled` is false. Each is counted for each person (their account, from their session
 * token, or failing that the address they are at: everyone at one address is not the same person, as a whole unit can share one) or, for the webhook policy, for
 * each address. A request over the limit is a 429 with `Retry-After` (the whole window) and the problem details with the code `rate-limited` (see `installProblems`),
 * and is counted in `fbs.rate_limit.rejections` by policy.
 *
 * A route is limited with `limited(RateLimitPolicies.EXPORT) { ... }`, inside the routes that authenticate, so the limit is for the person authentication found.
 */
fun Application.installRateLimits(core: CoreServices) {
    val options = RateLimitOptions.from(core.config)
    install(RateLimit) {
        for ((policy, default) in RateLimiting.defaults) {
            register(RateLimitName(policy)) {
                val limit = options.limits[policy]
                val permits = limit?.permitLimit?.takeIf { it > 0 } ?: default.permitLimit
                val window = limit?.windowSeconds?.takeIf { it > 0 } ?: default.windowSeconds
                if (options.enabled) rateLimiter(permits, window.seconds) else rateLimiter { _, _ -> RateLimiter.Unlimited }
                requestKey { call ->
                    if (policy == RateLimitPolicies.WEBHOOK) call.clientAddress
                    else call.principal<Principal>()?.claim("sub")?.takeIf { it.isNotEmpty() }?.let { "user:$it" } ?: "ip:${call.clientAddress}"
                }
                modifyResponse { call, state ->
                    if (state is RateLimiter.State.Exhausted) {
                        call.response.header(HttpHeaders.RetryAfter, window.toString())
                        core.metrics.rateLimitRejections.add(1, tags("policy" to policy))
                    }
                }
            }
        }
    }
}

/** What is limited by the policy [policy] (one of [RateLimitPolicies]) in [build]. */
fun Route.limited(policy: String, build: Route.() -> Unit): Route = rateLimit(RateLimitName(policy), build)
