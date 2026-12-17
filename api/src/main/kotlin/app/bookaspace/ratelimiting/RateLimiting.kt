package app.bookaspace.ratelimiting

import app.bookaspace.config.Configuration
import app.bookaspace.http.RateLimitPolicies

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
