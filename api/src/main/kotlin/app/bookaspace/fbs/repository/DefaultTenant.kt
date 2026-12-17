package app.bookaspace.fbs.repository

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.data.entities.toTenant
import java.util.UUID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll

/**
 * The one tenant the API serves until tenants are told apart by the request, set by `Storage:TenantSlug`. Bookings, users, facilities, the roster
 * and login codes, for the endpoints of the phone number sign-in, are those of this tenant.
 */
class DefaultTenant(private val db: Database, private val config: Configuration) {
    @Volatile
    private var tenant: Tenant? = null

    val slug: String get() = config["Storage:TenantSlug"] ?: "3sib"

    suspend fun getId(): UUID = get().id

    suspend fun get(): Tenant {
        tenant?.let { return it }
        val slug = slug
        val found = db.transaction { Tenants.selectAll().where { Tenants.slug eq slug }.firstOrNull()?.toTenant() }
            ?: throw IllegalStateException(
                "There is no tenant with the slug '$slug'. Set Storage:TenantSlug to the organisation the phone number sign-in is for.",
            )
        tenant = found
        return found
    }
}
