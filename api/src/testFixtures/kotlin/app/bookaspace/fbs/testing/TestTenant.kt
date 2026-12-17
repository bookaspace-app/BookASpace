package app.bookaspace.fbs.testing

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.Repositories
import app.bookaspace.fbs.facilities.Facility
import app.bookaspace.fbs.members.Member
import app.bookaspace.fbs.members.MemberRole
import app.bookaspace.fbs.members.MemberStatus
import app.bookaspace.fbs.members.NotificationScope
import app.bookaspace.fbs.repository.DefaultTenant
import app.bookaspace.fbs.tenants.Team
import app.bookaspace.fbs.tenants.Tenant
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

    val repos = Repositories(db)

    suspend fun addTeam(name: String): UUID = UUID.randomUUID().also { repos.tenants.insertTeam(Team(id = it, tenantId = tenantId, name = name)) }

    suspend fun addMember(
        name: String,
        phone: String?,
        teamId: UUID? = null,
        role: MemberRole = MemberRole.Member,
        status: MemberStatus = MemberStatus.Active,
        telegramChatId: String? = null,
        scope: NotificationScope = NotificationScope.None,
    ): UUID {
        val id = UUID.randomUUID()
        repos.members.insert(
            Member(
                id = id,
                tenantId = tenantId,
                displayName = name,
                phone = phone,
                teamId = teamId,
                role = role,
                status = status,
                legacyTelegramChatId = telegramChatId,
                notificationScope = scope,
            ),
        )
        return id
    }

    suspend fun addFacility(name: String, all: Boolean = false, vararg teams: UUID): UUID {
        val id = UUID.randomUUID()
        repos.facilities.insert(Facility(id = id, tenantId = tenantId, name = name, category = "Group", isAvailableToAll = all, teamIds = teams.toSet()))
        return id
    }

    companion object {
        suspend fun create(timeZone: String = "Asia/Singapore"): TestTenant {
            val db = TestDatabase.shared().connect()
            val id = UUID.randomUUID()
            val slug = "t${id.toString().replace("-", "")}".substring(0, 12)
            Repositories(db).tenants.insert(Tenant(id = id, slug = slug, name = "Test", timeZone = timeZone))
            return TestTenant(db, id, slug)
        }
    }
}
