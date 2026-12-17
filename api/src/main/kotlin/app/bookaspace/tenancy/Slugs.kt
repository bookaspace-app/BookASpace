package app.bookaspace.tenancy

/** What an organisation can be called in an address. */
object Slugs {
    /**
     * Words that mean something in the app's own addresses, or that people would take for the service itself, so
     * nobody can make an organisation that looks like it is one of them.
     */
    private val reserved = setOf(
        "admin", "administrator", "api", "app", "assets", "auth", "bot", "billing", "claim", "clerk", "dashboard", "docs", "bookaspace", "fbs",
        "health", "help", "invite", "invites", "legal", "login", "logout", "new", "onboarding", "openapi", "privacy",
        "root", "scalar", "settings", "signin", "signup", "static", "status", "support", "system", "telegram", "tenant",
        "tenants", "terms", "webhooks", "www",
    )

    private val pattern = Regex("^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])$")

    /** Lower case letters, digits and hyphens, from 3 to 63 characters, starting and ending with a letter or digit. */
    fun isValid(slug: String?): Boolean = slug != null && pattern.matches(slug) && !slug.contains("--")

    fun isReserved(slug: String): Boolean = slug in reserved
}
