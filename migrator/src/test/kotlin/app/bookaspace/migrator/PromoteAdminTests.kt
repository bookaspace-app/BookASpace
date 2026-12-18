package app.bookaspace.migrator

import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.migrator.commands.PromoteAdminCommand
import app.bookaspace.testing.BotUpdates
import app.bookaspace.testing.BotUpdates.postToBot
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/** The part of `ClaimsTests` that runs the migrator's `promote-admin` command. One organisation per test, as there. */
class PromoteAdminTests {
    private lateinit var factory: ClerkApiFactory
    private val chats = mutableMapOf<String, Long>()

    @BeforeEach
    fun create() {
        factory = ClerkApiFactory()
    }

    @AfterEach
    fun close() = factory.close()

    /** The state the import from the previous version left the organisation in: every member unclaimed, each with a legacy chat, and claiming on. */
    private suspend fun asImported() {
        for (phone in listOf(Users.BOOKER, Users.SAME_TEAM, Users.ALL_GROUP, Users.OTHER_TEAM, Users.ADMIN)) {
            val chat = Random.nextLong(1_000_000_000, 9_000_000_000)
            chats[phone] = chat
            val member = factory.repos.members.find(factory.memberIdOf(phone))!!
            factory.repos.members.save(member.copy(legacyTelegramChatId = chat.toString(), status = MemberStatus.Unclaimed))
        }

        factory.repos.tenants.save(factory.repos.tenants.find(factory.tenantId)!!.copy(isClaimingEnabled = true))
    }

    private fun person(name: String = "Claimer"): HttpClient = factory.clientFor(ClerkApiFactory.newUserId(), name)

    private suspend fun start(client: HttpClient, slug: String): String {
        val response = client.post("/Claims/$slug/Start")
        response.assertStatus(HttpStatusCode.OK)
        val url = response.json().jsonObject.getValue("url").jsonPrimitive.content
        return url.substring(url.indexOf("start=") + 6)
    }

    @Test
    fun `Promote admin exits with 1 when it cannot promote`() = runBlocking {
        asImported()
        val command = PromoteAdminCommand(factory.repos)
        val claimer = person()
        factory.postToBot(BotUpdates.text("/start ${start(claimer, factory.slug)}", chats.getValue(Users.BOOKER))).assertStatus(HttpStatusCode.OK)

        assertEquals(0, command.promote(factory.slug, Users.BOOKER))
        assertEquals(0, command.promote(factory.slug, Users.BOOKER))
        assertEquals(1, command.promote(factory.slug, Users.SAME_TEAM))
        assertEquals(1, command.promote(factory.slug, "+6500000000"))
        assertEquals(1, command.promote("no-such-org", Users.BOOKER))
        assertEquals(MemberRole.Admin, factory.repos.members.find(factory.memberIdOf(Users.BOOKER))!!.role)
    }
}
