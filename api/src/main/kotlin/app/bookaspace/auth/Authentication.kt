package app.bookaspace.auth

/**
 * Who is making a request, as the scheme that knew them found it: claims by type, as ASP.NET's `ClaimsPrincipal` held them. The cookie has `Phone`;
 * a Clerk session token has `sub`, `name`, `email`, `azp` and the rest of what Clerk puts in it.
 */
class Principal(val scheme: String, val claims: List<Pair<String, String>>) {
    companion object {
        const val CLERK = "Clerk"
        const val COOKIES = "Cookies"
    }

    /** The first claim of [type], or null. (`User.FindFirstValue` / `User.ClaimValue`) */
    fun claim(type: String): String? = claims.firstOrNull { it.first == type }?.second

    fun hasClaim(type: String): Boolean = claims.any { it.first == type }

    override fun toString(): String = "Principal($scheme, ${claims.map { it.first }})"
}
