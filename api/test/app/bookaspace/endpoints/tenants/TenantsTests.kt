package app.bookaspace.endpoints.tenants

import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.tenants.Tenant
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Making an organisation, finding it by its address, and what only its admins can change. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TenantsTests {
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun newSlug() = ClerkApiFactory.newSlug()

    private fun newUser() = ClerkApiFactory.newUserId()

    private fun clientFor(userId: String, name: String? = "Some One") = factory.clientFor(userId, name)

    private suspend fun create(client: HttpClient, slug: String, name: String = "Test Org", timeZone: String? = "Asia/Singapore"): HttpResponse =
        client.postJson("/tenants", jsonOf("name" to name, "slug" to slug, "timeZone" to timeZone))

    private suspend fun accountId(client: HttpClient): UUID = factory.accountIdOf(client)

    private suspend fun tenantOf(slug: String): Tenant = factory.repos.tenants.findBySlug(slug)!!

    private suspend fun slugTaken(slug: String): Boolean = factory.repos.tenants.findBySlug(slug) != null

    /** Makes someone a member of an organisation the way an invite would, for tests that aren't about how they got in. */
    private suspend fun join(client: HttpClient, slug: String, role: MemberRole = MemberRole.Member, status: MemberStatus = MemberStatus.Active) {
        val accountId = accountId(client)
        val tenant = tenantOf(slug)
        factory.repos.members.insert(Member(id = UUID.randomUUID(), tenantId = tenant.id, accountId = accountId, displayName = "A Member", role = role, status = status))
    }

    @Test
    fun `Anyone signed in can make an organisation and are its admin`() = runBlocking {
        val slug = newSlug()
        val client = clientFor(newUser(), "Founder")

        val response = create(client, slug, "Founders' Club", "Europe/London")

        response.assertStatus(HttpStatusCode.Created)
        val created = response.json()
        assertEquals(slug, created.str("slug"))
        assertEquals("Europe/London", created.str("timeZone"))

        val me = client.get("/me").json()
        val membership = me["memberships"].items().single()
        assertEquals(slug, membership.str("tenantSlug"))
        assertEquals("Admin", membership.str("role"))
        assertEquals("Active", membership.str("status"))
        assertEquals("Founder", membership.str("displayName"))

        val stored = tenantOf(slug)
        assertEquals("Founders' Club", stored.name)
        assertTrue(stored.requiresApproval)
        assertEquals(TenantStatus.Active, stored.status)
    }

    @Test
    fun `Without signing in nothing is made`() = runBlocking {
        val client = factory.createClient()
        val slug = newSlug()

        create(client, slug).assertStatus(HttpStatusCode.Unauthorized)
        assertFalse(slugTaken(slug))
    }

    @ParameterizedTest
    @ValueSource(strings = ["UPPER-case", "ab", "-leading", "trailing-", "double--hyphen", "has space", "under_score", "ünïcode", ""])
    fun `An address that is not lower case letters digits and hyphens is refused`(slug: String) = runBlocking {
        val client = clientFor(newUser())

        create(client, slug).assertStatus(HttpStatusCode.BadRequest)
        assertNull(factory.repos.tenants.findBySlug(slug))
    }

    @ParameterizedTest
    @ValueSource(strings = ["api", "admin", "tenants", "www"])
    fun `An address that means something in the app is refused`(slug: String) = runBlocking {
        val client = clientFor(newUser())

        val response = create(client, slug)

        response.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(response.text().contains("slug-reserved"))
    }

    @Test
    fun `A name or time zone that will not do is refused`() = runBlocking {
        val client = clientFor(newUser())

        create(client, newSlug(), name = "x").assertStatus(HttpStatusCode.BadRequest)
        create(client, newSlug(), name = "x".repeat(101)).assertStatus(HttpStatusCode.BadRequest)
        create(client, newSlug(), timeZone = "Mars/Olympus_Mons").assertStatus(HttpStatusCode.BadRequest)
        client.postJson("/tenants", jsonOf("name" to "Fine", "slug" to newSlug(), "defaultCountryCode" to "+65")).assertStatus(HttpStatusCode.BadRequest)
    }

    @Test
    fun `An address that is taken is a conflict and the organisation that has it is left alone`() = runBlocking {
        val first = clientFor(newUser())
        val second = clientFor(newUser())
        val slug = newSlug()
        create(first, slug, "First").assertStatus(HttpStatusCode.Created)

        val response = create(second, slug, "Second")

        response.assertStatus(HttpStatusCode.Conflict)
        assertTrue(response.text().contains("slug-taken"))
        assertEquals("First", tenantOf(slug).name)
        val me = second.get("/me").json()
        assertEquals(0, me["memberships"].items().size)
        // And one that was there before, such as a tenant carried over
        create(second, factory.slug).assertStatus(HttpStatusCode.Conflict)
    }

    @Test
    fun `Several at once for the same address make one and the others are told it is taken`() = runBlocking {
        val slug = newSlug()
        val clients = (0 until 8).map { clientFor(newUser()) }

        val statuses = coroutineScope { clients.map { c -> async(Dispatchers.IO) { create(c, slug).status } }.awaitAll() }

        assertEquals(1, statuses.count { it == HttpStatusCode.Created })
        assertEquals(7, statuses.count { it == HttpStatusCode.Conflict })
        assertNotNull(factory.repos.tenants.findBySlug(slug))
        // Whoever won is the only one of them who is a member of it
        val tenantId = tenantOf(slug).id
        assertEquals(1, factory.repos.members.ofTenant(tenantId).size)
    }

    @Test
    fun `Nobody can make more than the limit but it is theirs alone`() = runBlocking {
        val busy = clientFor(newUser())
        val other = clientFor(newUser())
        repeat(3) { create(busy, newSlug()).assertStatus(HttpStatusCode.Created) }

        val slug = newSlug()
        val response = create(busy, slug)

        response.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(response.text().contains("tenant-limit"))
        assertFalse(slugTaken(slug))
        create(other, newSlug()).assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `Requests at the same moment from one person cannot go over the limit together`() = runBlocking {
        val userId = newUser()
        val clients = (0 until 8).map { clientFor(userId) }
        // The account has to exist before they are made at once, as that is what is being locked
        clients[0].get("/me").assertStatus(HttpStatusCode.OK)

        val statuses = coroutineScope { clients.map { c -> async(Dispatchers.IO) { create(c, newSlug()).status } }.awaitAll() }

        assertEquals(3, statuses.count { it == HttpStatusCode.Created })
        assertEquals(5, statuses.count { it == HttpStatusCode.Forbidden })
        val accountId = factory.repos.accounts.findByClerkUserId(userId)!!.id
        assertEquals(3, factory.repos.tenants.countCreatedBy(accountId))
    }

    @Test
    fun `A member sees the organisation and who they are in it`() = runBlocking {
        val founder = clientFor(newUser(), "Founder")
        val slug = newSlug()
        create(founder, slug, "Founders' Club").assertStatus(HttpStatusCode.Created)

        val response = founder.get("/t/$slug")

        response.assertStatus(HttpStatusCode.OK)
        val org = response.json()
        assertEquals("Founders' Club", org.str("name"))
        assertEquals(30, org.int("slotMinutes"))
        val me = org["me"]
        assertEquals("Admin", me.str("role"))
        assertEquals("Founder", me.str("displayName"))
    }

    @Test
    fun `Someone who is not a member is told there is no such organisation the same as when there is not`() = runBlocking {
        val founder = clientFor(newUser())
        val outsider = clientFor(newUser())
        val slug = newSlug()
        create(founder, slug).assertStatus(HttpStatusCode.Created)

        val real = outsider.get("/t/$slug")
        val missing = outsider.get("/t/${newSlug()}")

        real.assertStatus(HttpStatusCode.NotFound)
        missing.assertStatus(HttpStatusCode.NotFound)
        assertEquals(missing.text(), real.text())
    }

    @Test
    fun `Someone who has left is told the same and someone waiting to be let in is told so`() = runBlocking {
        val founder = clientFor(newUser())
        val gone = clientFor(newUser())
        val waiting = clientFor(newUser())
        val slug = newSlug()
        create(founder, slug).assertStatus(HttpStatusCode.Created)
        join(gone, slug, status = MemberStatus.Removed)
        join(waiting, slug, status = MemberStatus.Pending)

        gone.get("/t/$slug").assertStatus(HttpStatusCode.NotFound)
        val response = waiting.get("/t/$slug")
        response.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(response.text().contains("pending"))
        // As problem details, which is how a refusal that says why is told from a session that has run out
        assertEquals("application/problem+json", response.mediaType())
    }

    @Test
    fun `An organisation that is suspended cannot be used even by its admin`() = runBlocking {
        val founder = clientFor(newUser())
        val slug = newSlug()
        create(founder, slug).assertStatus(HttpStatusCode.Created)
        factory.repos.tenants.save(tenantOf(slug).copy(status = TenantStatus.Suspended))

        founder.get("/t/$slug").assertStatus(HttpStatusCode.Forbidden)
        founder.get("/t/$slug/settings").assertStatus(HttpStatusCode.Forbidden)
    }

    @Test
    fun `Without signing in or with the phone number sign-in an organisation is not reachable`() = runBlocking {
        val founder = clientFor(newUser())
        val slug = newSlug()
        create(founder, slug).assertStatus(HttpStatusCode.Created)
        val none = factory.createClient()
        val phone = factory.createClientFor(Users.ADMIN)

        none.get("/t/$slug").assertStatus(HttpStatusCode.Unauthorized)
        phone.get("/t/$slug").assertStatus(HttpStatusCode.Unauthorized)
    }

    @Test
    fun `Being an admin of one organisation gives nothing in another`() = runBlocking {
        val first = clientFor(newUser())
        val second = clientFor(newUser())
        val mine = newSlug()
        val theirs = newSlug()
        create(first, mine).assertStatus(HttpStatusCode.Created)
        create(second, theirs, "Theirs").assertStatus(HttpStatusCode.Created)

        first.get("/t/$mine/settings").assertStatus(HttpStatusCode.OK)
        first.get("/t/$theirs").assertStatus(HttpStatusCode.NotFound)
        first.get("/t/$theirs/settings").assertStatus(HttpStatusCode.NotFound)
        val change = first.putJson("/t/$theirs/settings", jsonOf("name" to "Taken over", "timeZone" to "UTC", "defaultCountryCode" to "65", "slotMinutes" to 60, "requireApproval" to false))
        change.assertStatus(HttpStatusCode.NotFound)
        val stored = tenantOf(theirs)
        assertEquals("Theirs", stored.name)
        assertTrue(stored.requiresApproval)
    }

    @Test
    fun `An admin reads and changes the settings`(): Unit = runBlocking {
        val founder = clientFor(newUser())
        val slug = newSlug()
        create(founder, slug, "Before").assertStatus(HttpStatusCode.Created)

        val response =
            founder.putJson(
                "/t/$slug/settings",
                jsonOf("name" to " After ", "timeZone" to "America/New_York", "defaultCountryCode" to "1", "slotMinutes" to 15, "requireApproval" to false),
            )

        response.assertStatus(HttpStatusCode.OK)
        val settings = founder.get("/t/$slug/settings").json()
        assertEquals("After", settings.str("name"))
        assertEquals("America/New_York", settings.str("timeZone"))
        assertEquals("1", settings.str("defaultCountryCode"))
        assertEquals(15, settings.int("slotMinutes"))
        assertFalse(settings.bool("requireApproval"))
        val stored = tenantOf(slug)
        assertEquals("After", stored.name)
        assertEquals(slug, stored.slug)
        assertNotNull(stored.createdByAccountId)
    }

    @Test
    fun `Settings that will not do are refused and change nothing`() = runBlocking {
        val founder = clientFor(newUser())
        val slug = newSlug()
        create(founder, slug, "Before").assertStatus(HttpStatusCode.Created)
        fun good(name: String = "After", timeZone: String = "UTC", code: String = "65", slot: Int = 30) =
            jsonOf("name" to name, "timeZone" to timeZone, "defaultCountryCode" to code, "slotMinutes" to slot, "requireApproval" to true)

        val responses =
            listOf(
                founder.putJson("/t/$slug/settings", good(name = "x")),
                founder.putJson("/t/$slug/settings", good(timeZone = "Nowhere/Land")),
                founder.putJson("/t/$slug/settings", good(code = "+65")),
                founder.putJson("/t/$slug/settings", good(slot = 20)),
                founder.putJson("/t/$slug/settings", good(slot = 0)),
            )

        assertEquals(setOf(HttpStatusCode.BadRequest), responses.map { it.status }.toSet())
        assertEquals("Before", tenantOf(slug).name)
    }

    @Test
    fun `A member who is not an admin can see the organisation but not its settings`() = runBlocking {
        val founder = clientFor(newUser())
        val member = clientFor(newUser())
        val slug = newSlug()
        create(founder, slug, "Before").assertStatus(HttpStatusCode.Created)
        join(member, slug)

        member.get("/t/$slug").assertStatus(HttpStatusCode.OK)
        val read = member.get("/t/$slug/settings")
        read.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(read.text().contains("admin-only"))
        assertEquals("application/problem+json", read.mediaType())
        val change = member.putJson("/t/$slug/settings", jsonOf("name" to "Mine now", "timeZone" to "UTC", "defaultCountryCode" to "65", "slotMinutes" to 30, "requireApproval" to false))
        change.assertStatus(HttpStatusCode.Forbidden)
        val stored = tenantOf(slug)
        assertEquals("Before", stored.name)
        assertTrue(stored.requiresApproval)
    }

    @Test
    fun `A member changes what they are called and it is written down`() = runBlocking {
        val founder = clientFor(newUser(), "Founder")
        val slug = newSlug()
        create(founder, slug).assertStatus(HttpStatusCode.Created)

        val response = founder.putJson("/t/$slug/me", jsonOf("displayName" to " Sam Lee "))

        response.assertStatus(HttpStatusCode.OK)
        assertEquals("Sam Lee", response.json().str("displayName"))
        assertEquals("Sam Lee", founder.get("/t/$slug").json()["me"].str("displayName"))
        assertEquals("member.renamed", factory.repos.audit.recent(tenantOf(slug).id, 1).single().action)
        founder.putJson("/t/$slug/me", jsonOf("displayName" to " ")).assertStatus(HttpStatusCode.BadRequest)
    }

    @Test
    fun `Claiming places can be turned off and not on again`() = runBlocking {
        val founder = clientFor(newUser())
        val slug = newSlug()
        create(founder, slug).assertStatus(HttpStatusCode.Created)
        fun settings(claiming: Boolean) =
            jsonOf("name" to "Test Org", "timeZone" to "UTC", "defaultCountryCode" to "65", "slotMinutes" to 30, "requireApproval" to true, "claimingEnabled" to claiming)

        val on = founder.putJson("/t/$slug/settings", settings(true))
        on.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(on.text().contains("claim-cannot-enable"))

        factory.repos.tenants.save(tenantOf(slug).copy(isClaimingEnabled = true))
        founder.putJson("/t/$slug/settings", settings(false)).assertStatus(HttpStatusCode.OK)
        assertFalse(founder.get("/t/$slug/settings").json().bool("claimingEnabled"))
        assertFalse(tenantOf(slug).isClaimingEnabled)
    }
}
