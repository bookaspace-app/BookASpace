package app.bookaspace.endpoints

import app.bookaspace.claims.MemberPromotions
import app.bookaspace.claims.PromotionOutcome
import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.testing.BotUpdates
import app.bookaspace.testing.BotUpdates.postToBot
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import app.bookaspace.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * Claiming: a signed-in user attaches their Clerk account to the member imported for them, by opening a one-time Telegram link
 * from the chat the old version sent their login codes to (`Member.legacyTelegramChatId`). See `MemberClaims`.
 */
class ClaimsTests {
    /**
     * One factory, so one organisation, per test: `[ClassDataSource<ClerkApiFactory>]` without `Shared` made a new one for each test, and
     * these tests change the members of the organisation (claim them, share their chats), so they must not see each other's.
     */
    private lateinit var factory: ClerkApiFactory

    @BeforeEach
    fun create() {
        factory = ClerkApiFactory()
    }

    @AfterEach
    fun close() = factory.close()

    private val chats = mutableMapOf<String, Long>()

    /**
     * Puts the test organisation in the state the import from the previous version left it in: every member unclaimed, each with a
     * legacy chat, and claiming on.
     */
    private suspend fun asImported(claimEnabled: Boolean = true) {
        // Random chat IDs, as the database is shared with other tests
        for (phone in listOf(Users.BOOKER, Users.SAME_UNIT, Users.ALL_GROUP, Users.OTHER_UNIT, Users.ADMIN)) {
            val chat = Random.nextLong(1_000_000_000, 9_000_000_000)
            chats[phone] = chat
            change(phone) { it.copy(legacyTelegramChatId = chat.toString()) }
        }

        for (member in factory.repos.members.ofTenant(factory.tenantId)) factory.repos.members.save(member.copy(status = MemberStatus.Unclaimed))
        setClaiming(claimEnabled)
    }

    private suspend fun change(phone: String, change: (Member) -> Member) = factory.repos.members.save(change(stored(phone)))

    private suspend fun setClaiming(enabled: Boolean, tenantId: UUID = factory.tenantId) =
        factory.repos.tenants.save(factory.repos.tenants.find(tenantId)!!.copy(isClaimingEnabled = enabled))

    private fun chatOf(phone: String): Long = chats.getValue(phone)

    private fun person(name: String = "Claimer"): HttpClient = factory.clientFor(ClerkApiFactory.newUserId(), name)

    private suspend fun start(client: HttpClient, slug: String): String {
        val response = client.post("/Claims/$slug/Start")
        response.assertStatus(HttpStatusCode.OK)
        val url = response.json().jsonObject.getValue("url").jsonPrimitive.content
        return url.substring(url.indexOf("start=") + 6)
    }

    private suspend fun open(startParameter: String, chat: Long): HttpResponse = factory.postToBot(BotUpdates.text("/start $startParameter", chat))

    private suspend fun stored(phone: String): Member = factory.repos.members.find(factory.memberIdOf(phone))!!

    private fun lastMessageTo(chat: Long): String = factory.telegram.messages.last { it.chatId == chat }.text

    private suspend fun claimedCount(): Int = factory.repos.members.ofTenant(factory.tenantId).count { it.accountId != null }

    @Test
    fun `Opening the link from a members legacy chat attaches the account to that member`() = runBlocking {
        asImported()
        val client = person()
        val accountId = factory.accountIdOf(client)
        val before = stored(Users.BOOKER)

        val preview = client.get("/Claims/${factory.slug}")
        val parameter = start(client, factory.slug)
        val opened = open(parameter, chat = chatOf(Users.BOOKER))

        preview.assertStatus(HttpStatusCode.OK)
        assertEquals("Test", preview.json().jsonObject.getValue("organizationName").jsonPrimitive.content)
        assertTrue(parameter.startsWith("claim_"))
        opened.assertStatus(HttpStatusCode.OK)
        val after = stored(Users.BOOKER)
        assertEquals(accountId, after.accountId)
        assertEquals(MemberStatus.Active, after.status)
        assertEquals(MemberRole.Member, after.role)
        // The imported details are kept
        assertEquals(before.phone, after.phone)
        assertEquals(before.displayName, after.displayName)
        assertEquals(before.teamId, after.teamId)
        assertEquals(before.notificationScope, after.notificationScope)
        assertTrue(lastMessageTo(chatOf(Users.BOOKER)).contains("Welcome back, ${before.displayName}"))
        // They can use the organisation now, and the chat is connected to their account for notifications
        client.get("/t/${factory.slug}").assertStatus(HttpStatusCode.OK)
        assertTrue(client.get("/Me/Telegram").json().jsonObject.getValue("linked").jsonPrimitive.boolean)
        assertEquals(chatOf(Users.BOOKER).toString(), factory.repos.telegram.findByAccount(accountId)!!.chatId)
        assertNotNull(factory.repos.members.claimTokens(accountId, factory.tenantId).single().usedAt)
        // And it is written down, as done by them, without their name in it
        val written = factory.repos.audit.recent(factory.tenantId, 100).single { it.action == "member.claimed" }
        assertEquals(after.id, written.actorMemberId)
        assertEquals(after.id, written.targetId)
        assertEquals("Took over their place from the previous version.", written.summary)
    }

    @Test
    fun `A legacy admin who claims becomes a member`() = runBlocking {
        asImported()
        val client = person("Old admin")
        val parameter = start(client, factory.slug)
        change(Users.ADMIN) { it.copy(role = MemberRole.Admin) }

        open(parameter, chat = chatOf(Users.ADMIN)).assertStatus(HttpStatusCode.OK)

        assertEquals(MemberRole.Member, stored(Users.ADMIN).role)
        client.get("/t/${factory.slug}").assertStatus(HttpStatusCode.OK)
        client.get("/t/${factory.slug}/Settings").assertStatus(HttpStatusCode.Forbidden)
    }

    @Test
    fun `A chat with no imported member claims nothing and the link still works from the right chat`() = runBlocking {
        asImported()
        val client = person()
        val parameter = start(client, factory.slug)

        open(parameter, chat = 999999).assertStatus(HttpStatusCode.OK)

        assertTrue(lastMessageTo(999999).contains("not linked to anyone in Test"))
        assertEquals(0, claimedCount())
        open(parameter, chat = chatOf(Users.BOOKER)).assertStatus(HttpStatusCode.OK)
        assertEquals(MemberStatus.Active, stored(Users.BOOKER).status)
    }

    @Test
    fun `A link works once and a new one replaces it`() = runBlocking {
        asImported()
        val client = person()
        val old = start(client, factory.slug)
        val replacement = start(client, factory.slug)

        open(old, chat = chatOf(Users.BOOKER)).assertStatus(HttpStatusCode.OK)
        assertTrue(lastMessageTo(chatOf(Users.BOOKER)).contains("expired or has been used"))
        assertEquals(MemberStatus.Unclaimed, stored(Users.BOOKER).status)

        open(replacement, chat = chatOf(Users.BOOKER)).assertStatus(HttpStatusCode.OK)
        assertEquals(MemberStatus.Active, stored(Users.BOOKER).status)
        // Once used, opening it again does nothing
        open(replacement, chat = chatOf(Users.BOOKER)).assertStatus(HttpStatusCode.OK)
        assertTrue(lastMessageTo(chatOf(Users.BOOKER)).contains("expired or has been used"))
        assertEquals(1, claimedCount())
    }

    @Test
    fun `An expired link claims nothing`() = runBlocking {
        asImported()
        val client = person()
        val accountId = factory.accountIdOf(client)
        val parameter = start(client, factory.slug)
        for (token in factory.repos.members.claimTokens(accountId, factory.tenantId)) {
            factory.repos.members.saveClaimToken(token.copy(expiresAt = Instant.now().minus(5, ChronoUnit.SECONDS)))
        }

        open(parameter, chat = chatOf(Users.BOOKER)).assertStatus(HttpStatusCode.OK)

        assertTrue(lastMessageTo(chatOf(Users.BOOKER)).contains("expired or has been used"))
        assertEquals(MemberStatus.Unclaimed, stored(Users.BOOKER).status)
    }

    @Test
    fun `Only a private chat with a token that was issued can claim`() = runBlocking {
        asImported()
        val client = person()
        val parameter = start(client, factory.slug)

        factory.postToBot(BotUpdates.text("/start $parameter", chatOf(Users.BOOKER), "group")).assertStatus(HttpStatusCode.OK)
        open("claim_${"a".repeat(43)}", chat = chatOf(Users.BOOKER)).assertStatus(HttpStatusCode.OK)

        assertEquals(MemberStatus.Unclaimed, stored(Users.BOOKER).status)
        factory.postToBot(BotUpdates.text("/start $parameter", chatOf(Users.BOOKER)), secret = null).assertStatus(HttpStatusCode.Unauthorized)
        assertEquals(MemberStatus.Unclaimed, stored(Users.BOOKER).status)
    }

    @Test
    fun `When claiming is off the endpoints are 404 and links made earlier do nothing`() = runBlocking {
        asImported(claimEnabled = false)
        val client = person()

        client.get("/Claims/${factory.slug}").assertStatus(HttpStatusCode.NotFound)
        client.post("/Claims/${factory.slug}/Start").assertStatus(HttpStatusCode.NotFound)
        client.get("/Claims/no-such-organization").assertStatus(HttpStatusCode.NotFound)

        setClaiming(true)
        val parameter = start(client, factory.slug)
        setClaiming(false)
        open(parameter, chat = chatOf(Users.BOOKER)).assertStatus(HttpStatusCode.OK)

        assertTrue(lastMessageTo(chatOf(Users.BOOKER)).contains("not available"))
        assertEquals(MemberStatus.Unclaimed, stored(Users.BOOKER).status)
    }

    @Test
    fun `An existing member cannot claim and claiming needs sign in`() = runBlocking {
        asImported()
        val client = person()
        val accountId = factory.accountIdOf(client)
        change(Users.SAME_UNIT) { it.copy(accountId = accountId, status = MemberStatus.Active) }
        val nobody = factory.createClient()

        client.get("/Claims/${factory.slug}").assertStatus(HttpStatusCode.NotFound)
        client.post("/Claims/${factory.slug}/Start").assertStatus(HttpStatusCode.NotFound)
        nobody.get("/Claims/${factory.slug}").assertStatus(HttpStatusCode.Unauthorized)
        nobody.post("/Claims/${factory.slug}/Start").assertStatus(HttpStatusCode.Unauthorized)
    }

    @Test
    fun `Only unclaimed members can be claimed and a chat shared by two members claims neither`() = runBlocking {
        asImported()
        val client = person()
        val parameter = start(client, factory.slug)
        // Booker is already active rather than unclaimed, and AllGroup now has the same legacy chat as SameUnit
        change(Users.BOOKER) { it.copy(status = MemberStatus.Active) }
        val shared = chatOf(Users.SAME_UNIT)
        change(Users.ALL_GROUP) { it.copy(legacyTelegramChatId = shared.toString()) }

        open(parameter, chat = chatOf(Users.BOOKER)).assertStatus(HttpStatusCode.OK)
        assertTrue(lastMessageTo(chatOf(Users.BOOKER)).contains("not linked to anyone"))
        open(parameter, chat = shared).assertStatus(HttpStatusCode.OK)
        assertTrue(lastMessageTo(shared).contains("not linked to anyone"))

        assertEquals(0, claimedCount())
    }

    @Test
    fun `Links of several accounts opened from one chat at once claim the member once`() = runBlocking {
        asImported()
        val people = (0 until 5).map { person("Claimer $it") }
        val parameters = people.map { start(it, factory.slug) }

        val responses = coroutineScope { parameters.map { p -> async(Dispatchers.IO) { open(p, chat = chatOf(Users.BOOKER)) } }.awaitAll() }
        responses.forEach { it.assertStatus(HttpStatusCode.OK) }

        assertEquals(1, claimedCount())
        assertEquals(1, people.sumOf { person -> factory.repos.members.claimTokens(factory.accountIdOf(person), factory.tenantId).count { it.usedAt != null } })
        assertEquals(1, factory.telegram.messages.count { it.chatId == chatOf(Users.BOOKER) && it.text.startsWith("Welcome back") })
    }

    @Test
    fun `An organisation can turn claiming off but not back on`() = runBlocking {
        val org = factory.createOrg()
        setClaiming(true, org.tenantId)
        fun settings(claim: Boolean?) =
            """{"name":"Test Org","timeZone":"Asia/Singapore","defaultCountryCode":"65","slotMinutes":30,"requireApproval":true,"legacyClaimEnabled":$claim}"""

        val kept = org.admin.putJson("/t/${org.slug}/Settings", settings(null))
        val off = org.admin.putJson("/t/${org.slug}/Settings", settings(false))
        val on = org.admin.putJson("/t/${org.slug}/Settings", settings(true))

        assertTrue(kept.json().jsonObject.getValue("legacyClaimEnabled").jsonPrimitive.boolean)
        assertEquals(false, off.json().jsonObject.getValue("legacyClaimEnabled").jsonPrimitive.boolean)
        on.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(on.bodyAsText().contains("claim-cannot-enable"))
        assertEquals(false, factory.repos.tenants.find(org.tenantId)!!.isClaimingEnabled)
        // An organisation made in the app, not imported, can't turn it on either
        val plain = factory.createOrg()
        plain.admin.putJson("/t/${plain.slug}/Settings", settings(true)).assertStatus(HttpStatusCode.BadRequest)
        val read = plain.admin.get("/t/${plain.slug}/Settings").json()
        assertEquals(false, read.jsonObject.getValue("legacyClaimEnabled").jsonPrimitive.boolean)
    }

    @Test
    fun `Promote admin finds the member by phone and only promotes active members`() = runBlocking {
        asImported()
        val promotions = MemberPromotions(factory.db)
        val claimer = person()
        open(start(claimer, factory.slug), chat = chatOf(Users.BOOKER)).assertStatus(HttpStatusCode.OK)
        // Booker has claimed and has the number +6591234567, which a member of another organisation has too
        val other = factory.createOrg()
        factory.repos.members.insert(Member(id = UUID.randomUUID(), tenantId = other.tenantId, displayName = "Same number", phone = "+6591234567", status = MemberStatus.Active))
        change(Users.BOOKER) { it.copy(phone = "+6591234567") }

        val unclaimed = promotions.promote(factory.slug, Users.SAME_UNIT)
        val missing = promotions.promote(factory.slug, "+6500000000")
        val noOrg = promotions.promote("no-such-org", "+6591234567")
        // A local number is read in the organisation's country
        val promoted = promotions.promote(factory.slug, "9123 4567")
        val again = promotions.promote(factory.slug, "+65 9123 4567")

        assertEquals(PromotionOutcome.NotActive, unclaimed)
        assertEquals(PromotionOutcome.NoSuchMember, missing)
        assertEquals(PromotionOutcome.NoSuchOrganization, noOrg)
        assertEquals(PromotionOutcome.Promoted, promoted)
        assertEquals(PromotionOutcome.AlreadyAdmin, again)
        assertEquals(MemberRole.Admin, factory.repos.members.findByPhone(factory.tenantId, "+6591234567")!!.role)
        assertEquals(MemberRole.Member, factory.repos.members.findByPhone(other.tenantId, "+6591234567")!!.role)
        claimer.get("/t/${factory.slug}/Settings").assertStatus(HttpStatusCode.OK)
    }
}
