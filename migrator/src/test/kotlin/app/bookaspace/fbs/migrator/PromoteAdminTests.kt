package app.bookaspace.fbs.migrator

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.migrator.commands.PromoteAdminCommand
import app.bookaspace.fbs.testing.BotUpdates
import app.bookaspace.fbs.testing.BotUpdates.postToBot
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.json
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
    private lateinit var factory: ClerkFbsApiFactory
    private val chats = mutableMapOf<String, Long>()

    @BeforeEach
    fun create() {
        factory = ClerkFbsApiFactory()
    }

    @AfterEach
    fun close() = factory.close()

    /** The state the import from the previous version left the organisation in: every member unclaimed, each with a legacy chat, and claiming on. */
    private suspend fun asImported() {
        for (phone in listOf(Users.BOOKER, Users.SAME_UNIT, Users.ALL_GROUP, Users.OTHER_UNIT, Users.ADMIN)) {
            val chat = Random.nextLong(1_000_000_000, 9_000_000_000)
            chats[phone] = chat
            factory.db.execute("UPDATE TenantMember SET LegacyChatId = ? WHERE Id = ?", chat.toString(), factory.memberIdOf(phone))
        }

        factory.db.execute("UPDATE TenantMember SET Status = ? WHERE TenantId = ?", MemberStatus.Unclaimed, factory.tenantId)
        factory.db.execute("UPDATE Tenant SET LegacyClaimEnabled = ? WHERE Id = ?", true, factory.tenantId)
    }

    private fun person(name: String = "Claimer"): HttpClient = factory.clientFor(ClerkFbsApiFactory.newUserId(), name)

    private suspend fun start(client: HttpClient, slug: String): String {
        val response = client.post("/Claims/$slug/Start")
        response.assertStatus(HttpStatusCode.OK)
        val url = response.json().jsonObject.getValue("url").jsonPrimitive.content
        return url.substring(url.indexOf("start=") + 6)
    }

    @Test
    fun `Promote admin exits with 1 when it cannot promote`() = runBlocking {
        asImported()
        val command = PromoteAdminCommand(factory.db)
        val claimer = person()
        factory.postToBot(BotUpdates.text("/start ${start(claimer, factory.slug)}", chats.getValue(Users.BOOKER))).assertStatus(HttpStatusCode.OK)

        assertEquals(0, command.promote(factory.slug, Users.BOOKER))
        assertEquals(0, command.promote(factory.slug, Users.BOOKER))
        assertEquals(1, command.promote(factory.slug, Users.SAME_UNIT))
        assertEquals(1, command.promote(factory.slug, "+6500000000"))
        assertEquals(1, command.promote("no-such-org", Users.BOOKER))
        assertEquals(MemberRole.Admin, factory.db.find(TenantMembers, factory.memberIdOf(Users.BOOKER))!!.role)
    }
}
