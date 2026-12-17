package app.bookaspace.ratelimiting

import app.bookaspace.config.Configuration
import app.bookaspace.http.RateLimitPolicies
import app.bookaspace.http.RateLimiter
import app.bookaspace.http.RequestScope
import app.bookaspace.http.clientAddress
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.tags
import io.ktor.http.ContentType
import io.ktor.server.response.header
import java.util.concurrent.ConcurrentHashMap

/** How many of something are allowed in a window of time. */
class PolicyLimit(var permitLimit: Int = 0, var windowSeconds: Int = 0)

/** `RateLimits` in the configuration. */
class RateLimitOptions(
    /** Everything is allowed when this is off. */
    val enabled: Boolean = true,
    /** Overrides of [RateLimiting.defaults], by the name of the policy. */
    val limits: Map<String, PolicyLimit> = emptyMap(),
) {
    companion object {
        fun from(config: Configuration): RateLimitOptions {
            val section = config.section("RateLimits")
            val limits = section.section("Limits").children().associateWith { name ->
                val limit = section.section("Limits:$name")
                PolicyLimit(limit.getInt("PermitLimit") ?: 0, limit.getInt("WindowSeconds") ?: 0)
            }

            return RateLimitOptions(section.getBoolean("Enabled", true), limits)
        }
    }
}

/** What is limited, and how much, unless the configuration says otherwise. The names are [RateLimitPolicies]'. */
object RateLimiting {
    val defaults: Map<String, PolicyLimit> =
        mapOf(
            RateLimitPolicies.CREATE_ORGANIZATION to PolicyLimit(permitLimit = 10, windowSeconds = 3600),
            RateLimitPolicies.JOIN to PolicyLimit(permitLimit = 30, windowSeconds = 600),
            RateLimitPolicies.LINK_TELEGRAM to PolicyLimit(permitLimit = 20, windowSeconds = 600),
            RateLimitPolicies.WEBHOOK to PolicyLimit(permitLimit = 120, windowSeconds = 60),
            RateLimitPolicies.EXPORT to PolicyLimit(permitLimit = 5, windowSeconds = 600),
        )
}

/**
 * The rate limiter of the routes of the old router, which is going with it (the Ktor routes use [installRateLimits]).
 *
 * As `AddBookASpaceRateLimiting` set it up: each policy is a fixed window limiter, one for each person (their account, from their
 * session token, or failing that the address they are at; everyone at one address is not the same person, as a whole unit can share one), or, for
 * the webhook policy, for each address. A window starts when the first request of its partition arrives and the permits come back every window
 * after that; nothing is queued. A request over the limit is a 429 with `Retry-After` (the whole window, as ASP.NET says) and a problem details body
 * with the code `rate-limited`, and is counted in `bookaspace.rate_limit.rejections` by policy.
 *
 * The limits are read from the configuration when the first request needs them, as the policies were in C#, so a test's configuration is the one that is used.
 */
@Deprecated("For the old router, which is going: use limited { } on a Ktor route")
class BookASpaceRateLimiter(private val config: Configuration, private val metrics: BookASpaceMetrics, private val nanoTime: () -> Long = System::nanoTime) : RateLimiter {
    private val options: RateLimitOptions by lazy { RateLimitOptions.from(config) }

    private class Window(var start: Long, var count: Int)

    private val windows = ConcurrentHashMap<Pair<String, String>, Window>()
    private var lastSweep = nanoTime()

    override suspend fun admit(policy: String, scope: RequestScope): Boolean {
        val defaults = RateLimiting.defaults[policy] ?: return true
        if (!options.enabled) return true

        val limit = options.limits[policy]
        val permits = limit?.permitLimit?.takeIf { it > 0 } ?: defaults.permitLimit
        val windowSeconds = limit?.windowSeconds?.takeIf { it > 0 } ?: defaults.windowSeconds
        val window = windowSeconds * 1_000_000_000L

        val key = if (policy == RateLimitPolicies.WEBHOOK) scope.call.clientAddress else personOf(scope)
        val now = nanoTime()
        sweep(now)
        val admitted =
            synchronized(windows) {
                val current = windows.getOrPut(policy to key) { Window(now, 0) }
                // Whole windows have gone by since it began
                if (now - current.start >= window) {
                    current.start += (now - current.start) / window * window
                    current.count = 0
                }

                if (current.count < permits) {
                    current.count++
                    true
                } else {
                    false
                }
            }

        if (admitted) return true

        // The policy is the one whose name was set on the endpoint, which is ours and not something sent
        metrics.rateLimitRejections.add(1, tags("policy" to policy))
        scope.call.response.header("Retry-After", windowSeconds.toString())
        scope.sendBytes(REJECTION.toByteArray(Charsets.UTF_8), ContentType.parse("application/problem+json"), 429)
        return false
    }

    /** Forgets partitions whose window is long over, so that what is kept doesn't grow with everyone who has ever asked. */
    private fun sweep(now: Long) {
        if (now - lastSweep < SWEEP_NANOS) return
        synchronized(windows) {
            lastSweep = now
            val longest = RateLimiting.defaults.values.maxOf { it.windowSeconds }.coerceAtLeast(options.limits.values.maxOfOrNull { it.windowSeconds } ?: 0) * 1_000_000_000L
            windows.entries.removeIf { now - it.value.start >= longest * 2 }
        }
    }

    /**
     * Who is asking: their account, from their session token, or failing that the address they are at. Everyone at one
     * address is not the same person, as a whole unit can share one.
     */
    private fun personOf(scope: RequestScope): String = scope.principal?.claim("sub")?.takeIf { it.isNotEmpty() }?.let { "user:$it" } ?: "ip:${scope.call.clientAddress}"

    private companion object {
        const val REJECTION = """{"title":"Too many requests","status":429,"detail":"Wait a little and try again.","code":"rate-limited"}"""
        const val SWEEP_NANOS = 60_000_000_000L
    }
}
