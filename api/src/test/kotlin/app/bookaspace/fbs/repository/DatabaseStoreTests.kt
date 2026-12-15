package app.bookaspace.fbs.repository

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.RosterEntries
import app.bookaspace.fbs.data.entities.RosterEntry
import app.bookaspace.fbs.entities.User
import app.bookaspace.fbs.testing.TestDatabase
import app.bookaspace.fbs.testing.TestTenant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * What the database-backed stores do that the API tests, which go through the same seeded people and
 * facilities every time, don't reach.
 */
class DatabaseStoreTests {
    @Test
    fun `A facility nobody can book has no scope rather than an empty one`() = runBlocking {
        val tenancy = TestTenant.create()
        tenancy.addFacility("Nobody")

        val facilities = DatabaseFacilityRepository(tenancy.db, tenancy.default).getList()

        assertNull(facilities.single().scope)
    }

    @Test
    fun `A facility open to everyone is scoped to All`() = runBlocking {
        val tenancy = TestTenant.create()
        tenancy.addFacility("Everyone", all = true)

        val facilities = DatabaseFacilityRepository(tenancy.db, tenancy.default).getList()

        assertEquals(listOf("All"), facilities.single().scope)
    }

    @Test
    fun `A facility is scoped to the names of the units that can book it`() = runBlocking {
        val tenancy = TestTenant.create()
        val bravo = tenancy.addUnit("Bravo")
        val alpha = tenancy.addUnit("Alpha")
        tenancy.addUnit("Charlie")
        tenancy.addFacility("Some", false, bravo, alpha)

        val facilities = DatabaseFacilityRepository(tenancy.db, tenancy.default).getList()

        assertEquals(listOf("Alpha", "Bravo"), facilities.single().scope!!.sorted())
    }

    @Test
    fun `Facilities of another tenant are not seen`() = runBlocking {
        val mine = TestTenant.create()
        val theirs = TestTenant.create()
        mine.addFacility("Mine", all = true)
        theirs.addFacility("Theirs", all = true)

        val facilities = DatabaseFacilityRepository(mine.db, mine.default).getList()

        assertEquals(listOf("Mine"), facilities.mapNotNull { it.name })
    }

    @Test
    fun `A member is a user with their unit and a phone number the way the api shows it`() = runBlocking {
        val tenancy = TestTenant.create()
        val unit = tenancy.addUnit("Alpha")
        tenancy.addMember("CPT Booker", "+6591234567", unit, MemberRole.Admin)

        val user = DatabaseUserRepository(tenancy.db, tenancy.default).getList().single()

        assertEquals("CPT Booker", user.name)
        assertEquals("Alpha", user.unit)
        assertEquals("6591234567", user.phone)
        assertTrue(user.isAdmin)
    }

    @Test
    fun `A member with no unit or phone is still a user`() = runBlocking {
        val tenancy = TestTenant.create()
        tenancy.addMember("Nobody", phone = null)

        val repository = DatabaseUserRepository(tenancy.db, tenancy.default)
        val user = repository.getList().single()

        assertNull(user.unit)
        assertNull(user.phone)
        assertEquals(0, repository.getByPhone().size)
    }

    @Test
    fun `A removed member is no longer a user`() = runBlocking {
        val tenancy = TestTenant.create()
        tenancy.addMember("Here", "+6591111111")
        tenancy.addMember("Gone", "+6592222222", status = MemberStatus.Removed)

        val users = DatabaseUserRepository(tenancy.db, tenancy.default).getList()

        assertEquals(listOf("Here"), users.mapNotNull { it.name })
    }

    @Test
    fun `Updating a user saves their chat role and notifications only`() = runBlocking {
        val tenancy = TestTenant.create()
        tenancy.addMember("CPT Booker", "+6591234567")
        val repository = DatabaseUserRepository(tenancy.db, tenancy.default)

        val user = repository.getList().single()
        user.telegramChatId = "4242"
        user.isAdmin = true
        user.notificationGroup = NotificationScope.Unit.toString()
        user.name = "Not saved"
        repository.update(user)

        val saved = repository.getList().single()
        assertEquals("4242", saved.telegramChatId)
        assertTrue(saved.isAdmin)
        assertEquals("Unit", saved.notificationGroup)
        assertEquals("CPT Booker", saved.name)
    }

    @Test
    fun `Updating someone who is not a member fails`() = runBlocking {
        val tenancy = TestTenant.create()
        val repository = DatabaseUserRepository(tenancy.db, tenancy.default)

        assertFailsWith<IllegalStateException> { repository.update(User(name = "Stranger", phone = "6590000000")) }
        Unit
    }

    @Test
    fun `The roster has phone numbers the way the api shows them`() = runBlocking {
        val tenancy = TestTenant.create()
        tenancy.db.insert(RosterEntries, RosterEntry(id = UUID.randomUUID(), tenantId = tenancy.tenantId, name = "PTE Roster", unit = "Alpha", phone = "+6598765432"))

        val entry = DatabaseNominalRollRepository(tenancy.db, tenancy.default).getList().single()

        assertEquals("PTE Roster", entry.name)
        assertEquals("Alpha", entry.unit)
        assertEquals("6598765432", entry.phone)
    }

    @Test
    fun `A tenant that does not exist says how to fix it`() = runBlocking {
        val db = TestDatabase.shared().connect()
        val tenant = DefaultTenant(db, Configuration.of("Storage:TenantSlug" to "no-such-tenant"))

        val exception = assertFailsWith<IllegalStateException> { tenant.getId() }

        assertTrue(exception.message!!.contains("no-such-tenant"))
        assertTrue(exception.message!!.contains("Storage:TenantSlug"))
    }
}
