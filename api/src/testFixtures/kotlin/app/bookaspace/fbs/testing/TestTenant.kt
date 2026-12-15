package app.bookaspace.fbs.testing

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.data.entities.FacilityUnitAccess
import app.bookaspace.fbs.data.entities.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.OrgUnit
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.data.entities.Units
import app.bookaspace.fbs.repository.DefaultTenant
import java.util.UUID

/**
 * A tenant of its own in the shared test database, with the people and facilities a test adds to it, for tests of the database stores that go
 * straight to them rather than through the API.
 *
 * Not ported yet: `BookingServiceFor(db, signal)`, which makes the `DatabaseBookingService`. The LegacyBookings slice adds it
 * (`fun bookingServiceFor(db: Database, signal: OutboxSignal = OutboxSignal())`) once that service is ported.
 */
class TestTenant private constructor(
    /** For adding to and looking at what is stored. Use [newClient] for anything being tested. */
    val db: Database,
    val tenantId: UUID,
    val slug: String,
) {
    /** A client of the database that hasn't been used for anything else. */
    suspend fun newClient(): Database = TestDatabase.shared().connect()

    fun defaultTenantFor(db: Database): DefaultTenant = DefaultTenant(db, Configuration.of("Storage:TenantSlug" to slug))

    val default: DefaultTenant get() = defaultTenantFor(db)

    suspend fun addUnit(name: String): UUID {
        val id = UUID.randomUUID()
        db.insert(Units, OrgUnit(id = id, tenantId = tenantId, name = name))
        return id
    }

    suspend fun addMember(
        name: String,
        phone: String?,
        unitId: UUID? = null,
        role: MemberRole = MemberRole.Member,
        status: MemberStatus = MemberStatus.Active,
        telegramChatId: String? = null,
        scope: NotificationScope = NotificationScope.None,
    ): UUID {
        val id = UUID.randomUUID()
        db.insert(
            TenantMembers,
            TenantMember(
                id = id,
                tenantId = tenantId,
                displayName = name,
                phone = phone,
                unitId = unitId,
                role = role,
                status = status,
                legacyChatId = telegramChatId,
                notificationScope = scope,
            ),
        )
        return id
    }

    suspend fun addFacility(name: String, all: Boolean = false, vararg units: UUID): UUID {
        val id = UUID.randomUUID()
        db.insert(Facilities, Facility(id = id, tenantId = tenantId, name = name, group = "Group", availableToAll = all))
        for (unit in units) {
            db.insert(FacilityUnitAccesses, FacilityUnitAccess(id = UUID.randomUUID(), tenantId = tenantId, facilityId = id, unitId = unit))
        }

        return id
    }

    companion object {
        suspend fun create(timeZone: String = "Asia/Singapore"): TestTenant {
            val db = TestDatabase.shared().connect()
            val id = UUID.randomUUID()
            val slug = "t${id.toString().replace("-", "")}".substring(0, 12)
            db.insert(Tenants, Tenant(id = id, slug = slug, name = "Test", timeZone = timeZone))
            return TestTenant(db, id, slug)
        }
    }
}
