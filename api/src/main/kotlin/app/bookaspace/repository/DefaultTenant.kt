package app.bookaspace.repository

import app.bookaspace.config.Configuration
import app.bookaspace.data.Database
import app.bookaspace.tenants.Tenant
import app.bookaspace.tenants.TenantRepository

/**
 * The one tenant the API serves until tenants are told apart by the request, set by `Storage:TenantSlug`. Bookings, users, facilities, the roster
 * and login codes, for the endpoints of the phone number sign-in, are those of this tenant.
 */
class DefaultTenant(db: Database, private val config: Configuration) {
    private val tenants = TenantRepository(db)

    @Volatile
    private var tenant: Tenant? = null

    val slug: String get() = config["Storage:TenantSlug"] ?: "3sib"

    suspend fun getId() = get().id

    suspend fun get(): Tenant {
        tenant?.let { return it }
        val slug = slug
        val found = tenants.findBySlug(slug)
            ?: throw IllegalStateException(
                "There is no tenant with the slug '$slug'. Set Storage:TenantSlug to the organisation the phone number sign-in is for.",
            )
        tenant = found
        return found
    }
}
