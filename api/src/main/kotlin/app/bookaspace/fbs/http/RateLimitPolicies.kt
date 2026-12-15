package app.bookaspace.fbs.http

/**
 * The names of what is limited, and for whom, that endpoints give as their `policy` (`RequireRateLimiting`). Each is counted separately, so using one
 * doesn't use up another. The limits themselves, and the limiter, are the Platform slice's.
 */
object RateLimitPolicies {
    /** Making an organisation: a person can only make a few anyway, and this stops trying to fill the database faster than that. */
    const val CREATE_ORGANIZATION = "create-organization"

    /** Looking at and using a link to join, or to claim a place: the links can't be guessed, and this stops trying. */
    const val JOIN = "join"

    /** Making links to connect Telegram, each of which is stored until it runs out. */
    const val LINK_TELEGRAM = "link-telegram"

    /** Webhooks, which anyone can send to, so each address gets so many. */
    const val WEBHOOK = "webhook"

    /** Downloading a copy of somebody's, or an organisation's, data, which takes a lot of reading. */
    const val EXPORT = "export"
}
