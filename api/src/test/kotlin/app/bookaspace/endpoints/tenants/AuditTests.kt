package app.bookaspace.endpoints.tenants

import app.bookaspace.audit.AuditEntry
import app.bookaspace.auth.clerk.AccountErasure
import app.bookaspace.members.MemberRole
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.net.URLEncoder
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** What admins do to an organisation being written down, and shown to them. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuditTests {
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun auditOf(client: HttpClient, slug: String, query: String = ""): List<JsonElement> {
        val response = client.get("/t/$slug/Audit$query")
        response.assertStatus(HttpStatusCode.OK)
        return response.json().items()
    }

    private fun actions(entries: List<JsonElement>) = entries.map { it.str("action")!! }

    private fun summaries(entries: List<JsonElement>) = entries.map { it.str("summary")!! }

    private suspend fun idOf(response: io.ktor.client.statement.HttpResponse): UUID {
        response.ensureSuccess()
        return response.id()
    }

    private fun escape(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

    @Test
    fun `What an admin changes is written down with who did it the latest first`() = runBlocking {
        val org = factory.createOrg(founderName = "Founder Name")
        val slug = org.slug

        org.admin
            .putJson("/t/$slug/Settings", jsonOf("name" to "Renamed Org", "timeZone" to "Asia/Singapore", "defaultCountryCode" to "65", "slotMinutes" to 15, "requireApproval" to true))
            .ensureSuccess()
        val team = idOf(org.admin.postJson("/t/$slug/Teams", jsonOf("name" to "Design")))
        org.admin.putJson("/t/$slug/Teams/$team", jsonOf("name" to "Support")).ensureSuccess()
        val facility = idOf(org.admin.postJson("/t/$slug/Facilities", jsonOf("name" to "Hall", "availableToAll" to true)))
        org.admin.putJson("/t/$slug/Facilities/$facility", jsonOf("name" to "Big Hall", "availableToAll" to true)).ensureSuccess()
        val invite = idOf(org.admin.postJson("/t/$slug/Invites", jsonOf("role" to "Admin", "expiresInDays" to 1, "maxUses" to 1)))
        org.admin.deleteIt("/t/$slug/Invites/$invite").ensureSuccess()
        org.admin.deleteIt("/t/$slug/Facilities/$facility").ensureSuccess()
        org.admin.deleteIt("/t/$slug/Teams/$team").ensureSuccess()

        val entries = auditOf(org.admin, slug)

        assertEquals(
            listOf("team.deleted", "facility.deleted", "invite.stopped", "invite.created", "facility.changed", "facility.created", "team.renamed", "team.created", "settings.changed", "tenant.created"),
            actions(entries),
        )
        assertEquals(
            listOf(
                "Deleted the team Support.",
                "Deleted the facility Big Hall.",
                "Stopped an invite link.",
                "Made an invite link to join as an admin, for 1 day and up to 1 person.",
                "Changed the facility Hall, which is now Big Hall.",
                "Added the facility Hall.",
                "Renamed the team Design to Support.",
                "Added the team Design.",
                "Changed the settings: name, shortest booking.",
                "Made the organisation.",
            ),
            summaries(entries),
        )
        assertTrue(entries.all { it["actor"].str("displayName") == "Founder Name" })
        assertEquals("team", entries[0].str("targetType"))
        assertEquals(team, entries[0].guid("targetId"))
        val times = entries.map { OffsetDateTime.parse(it.str("at")!!).toInstant() }
        assertEquals(times.sortedDescending(), times)
    }

    @Test
    fun `Nothing is written when nothing changed or the change was refused`() = runBlocking {
        val org = factory.createOrg()
        val slug = org.slug
        val team = idOf(org.admin.postJson("/t/$slug/Teams", jsonOf("name" to "Design")))
        val invite = idOf(org.admin.postJson("/t/$slug/Invites", "{}"))
        org.addFacility("Hall")
        org.addMember(teamId = team)
        val before = auditOf(org.admin, slug).size

        // The same settings, the same name, a name that is taken, a team that is in use, the same link stopped twice
        org.admin
            .putJson("/t/$slug/Settings", jsonOf("name" to "Test Org", "timeZone" to "Asia/Singapore", "defaultCountryCode" to "65", "slotMinutes" to 30, "requireApproval" to true))
            .ensureSuccess()
        org.admin.putJson("/t/$slug/Teams/$team", jsonOf("name" to "Design")).ensureSuccess()
        org.admin.postJson("/t/$slug/Teams", jsonOf("name" to "Design")).assertStatus(HttpStatusCode.Conflict)
        org.admin.deleteIt("/t/$slug/Teams/$team").assertStatus(HttpStatusCode.Conflict)
        org.admin.postJson("/t/$slug/Facilities", jsonOf("name" to "Hall", "availableToAll" to true)).assertStatus(HttpStatusCode.Conflict)
        org.admin.deleteIt("/t/$slug/Invites/$invite").ensureSuccess()
        org.admin.deleteIt("/t/$slug/Invites/$invite").ensureSuccess()

        val after = auditOf(org.admin, slug)
        assertEquals(before + 1, after.size)
        assertEquals("invite.stopped", after[0].str("action"))
    }

    @Test
    fun `Only admins can read it and an organisation sees only its own`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val (member, _) = org.addMember()
        org.admin.postJson("/t/${org.slug}/Teams", jsonOf("name" to "Mine"))
        other.admin.postJson("/t/${other.slug}/Teams", jsonOf("name" to "Theirs"))

        member.get("/t/${org.slug}/Audit").assertStatus(HttpStatusCode.Forbidden)
        other.admin.get("/t/${org.slug}/Audit").assertStatus(HttpStatusCode.NotFound)
        val nobody = factory.createClient()
        assertNotEquals(HttpStatusCode.OK, nobody.get("/t/${org.slug}/Audit").status)

        assertEquals(listOf("Added the team Mine.", "Made the organisation."), summaries(auditOf(org.admin, org.slug)))
        assertEquals(listOf("Added the team Theirs.", "Made the organisation."), summaries(auditOf(other.admin, other.slug)))
    }

    @Test
    fun `It is asked for a page at a time from the latest back`() = runBlocking {
        val org = factory.createOrg()
        for (i in 1..5) {
            org.admin.postJson("/t/${org.slug}/Teams", jsonOf("name" to "Crew $i")).ensureSuccess()
        }

        val first = auditOf(org.admin, org.slug, "?limit=2")
        val second = auditOf(org.admin, org.slug, "?limit=2&before=${escape(first.last().str("at")!!)}")
        val third = auditOf(org.admin, org.slug, "?limit=2&before=${escape(second.last().str("at")!!)}")

        assertEquals(listOf("Added the team Crew 5.", "Added the team Crew 4."), summaries(first))
        assertEquals(listOf("Added the team Crew 3.", "Added the team Crew 2."), summaries(second))
        assertEquals(listOf("Added the team Crew 1.", "Made the organisation."), summaries(third))
        assertEquals(1, auditOf(org.admin, org.slug, "?limit=0").size)
    }

    @Test
    fun `A page is never more than 200 however many are asked for`() = runBlocking {
        val org = factory.createOrg()
        val start = Instant.now().minus(1, ChronoUnit.DAYS)
        for (i in 0 until 210) {
            factory.repos.audit.add(
                AuditEntry(id = UUID.randomUUID(), tenantId = org.tenantId, actorMemberId = null, action = "team.created", targetType = null, targetId = null, summary = "Added the team $i.", occurredAt = start.plusSeconds(i.toLong())),
            )
        }

        assertEquals(200, auditOf(org.admin, org.slug, "?limit=100000").size)
        assertEquals(50, auditOf(org.admin, org.slug).size)
    }

    @Test
    fun `When somebodys account is erased what they did stays and they are a former member`() = runBlocking {
        val org = factory.createOrg(founderName = "Leaving Founder")
        val (other, _) = org.addMember("Staying Admin", MemberRole.Admin)
        org.admin.postJson("/t/${org.slug}/Teams", jsonOf("name" to "Design")).ensureSuccess()
        // What is written down has no name of a person in it: it is worked out when it is read
        val written = factory.repos.audit.recent(org.tenantId, 100)
        assertFalse(written.any { it.summary.contains("Leaving", ignoreCase = true) })

        val accountId = factory.accountIdOf(org.admin)
        val clerkUserId = factory.db.queryOne("SELECT ClerkUserId FROM UserAccount WHERE Id = ?", accountId) { it.string(1) }!!
        assertTrue(AccountErasure(factory.repos, BookASpaceMetrics.noop(), Clock.systemUTC()).erase(clerkUserId))

        val entries = auditOf(other, org.slug)
        assertEquals(2, entries.size)
        assertTrue(entries.all { it["actor"].str("displayName") == "Former member" })
        assertEquals("Added the team Design.", entries[0].str("summary"))
    }
}
