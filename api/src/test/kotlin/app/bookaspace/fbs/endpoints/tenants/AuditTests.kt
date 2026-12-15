package app.bookaspace.fbs.endpoints.tenants

import app.bookaspace.fbs.data.entities.AuditEntries
import app.bookaspace.fbs.data.entities.AuditEntry
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.tenancy.TenantSuspensions
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.ClerkTestIssuer
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import app.bookaspace.fbs.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.net.URLEncoder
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
import kotlinx.serialization.json.JsonNull
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** What admins do to an organisation being written down, and shown to them. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuditTests {
    private val factory = ClerkFbsApiFactory()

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
        val unit = idOf(org.admin.postJson("/t/$slug/Units", jsonOf("name" to "Alpha")))
        org.admin.putJson("/t/$slug/Units/$unit", jsonOf("name" to "Bravo")).ensureSuccess()
        val facility = idOf(org.admin.postJson("/t/$slug/Facilities", jsonOf("name" to "Hall", "availableToAll" to true)))
        org.admin.putJson("/t/$slug/Facilities/$facility", jsonOf("name" to "Big Hall", "availableToAll" to true)).ensureSuccess()
        val invite = idOf(org.admin.postJson("/t/$slug/Invites", jsonOf("role" to "Admin", "expiresInDays" to 1, "maxUses" to 1)))
        org.admin.deleteIt("/t/$slug/Invites/$invite").ensureSuccess()
        org.admin.deleteIt("/t/$slug/Facilities/$facility").ensureSuccess()
        org.admin.deleteIt("/t/$slug/Units/$unit").ensureSuccess()

        val entries = auditOf(org.admin, slug)

        assertEquals(
            listOf("unit.deleted", "facility.deleted", "invite.stopped", "invite.created", "facility.changed", "facility.created", "unit.renamed", "unit.created", "settings.changed", "tenant.created"),
            actions(entries),
        )
        assertEquals(
            listOf(
                "Deleted the unit Bravo.",
                "Deleted the facility Big Hall.",
                "Stopped an invite link.",
                "Made an invite link to join as an admin, for 1 day and up to 1 person.",
                "Changed the facility Hall, which is now Big Hall.",
                "Added the facility Hall.",
                "Renamed the unit Alpha to Bravo.",
                "Added the unit Alpha.",
                "Changed the settings: name, shortest booking.",
                "Made the organisation.",
            ),
            summaries(entries),
        )
        assertTrue(entries.all { it["actor"].str("displayName") == "Founder Name" })
        assertEquals("unit", entries[0].str("targetType"))
        assertEquals(unit, entries[0].guid("targetId"))
        val times = entries.map { OffsetDateTime.parse(it.str("at")!!).toInstant() }
        assertEquals(times.sortedDescending(), times)
    }

    @Test
    fun `Nothing is written when nothing changed or the change was refused`() = runBlocking {
        val org = factory.createOrg()
        val slug = org.slug
        val unit = idOf(org.admin.postJson("/t/$slug/Units", jsonOf("name" to "Alpha")))
        val invite = idOf(org.admin.postJson("/t/$slug/Invites", "{}"))
        org.addFacility("Hall")
        org.addMember(unitId = unit)
        val before = auditOf(org.admin, slug).size

        // The same settings, the same name, a name that is taken, a unit that is in use, the same link stopped twice
        org.admin
            .putJson("/t/$slug/Settings", jsonOf("name" to "Test Org", "timeZone" to "Asia/Singapore", "defaultCountryCode" to "65", "slotMinutes" to 30, "requireApproval" to true))
            .ensureSuccess()
        org.admin.putJson("/t/$slug/Units/$unit", jsonOf("name" to "Alpha")).ensureSuccess()
        org.admin.postJson("/t/$slug/Units", jsonOf("name" to "Alpha")).assertStatus(HttpStatusCode.Conflict)
        org.admin.deleteIt("/t/$slug/Units/$unit").assertStatus(HttpStatusCode.Conflict)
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
        org.admin.postJson("/t/${org.slug}/Units", jsonOf("name" to "Mine"))
        other.admin.postJson("/t/${other.slug}/Units", jsonOf("name" to "Theirs"))

        member.get("/t/${org.slug}/Audit").assertStatus(HttpStatusCode.Forbidden)
        other.admin.get("/t/${org.slug}/Audit").assertStatus(HttpStatusCode.NotFound)
        val nobody = factory.createClient()
        assertNotEquals(HttpStatusCode.OK, nobody.get("/t/${org.slug}/Audit").status)

        assertEquals(listOf("Added the unit Mine.", "Made the organisation."), summaries(auditOf(org.admin, org.slug)))
        assertEquals(listOf("Added the unit Theirs.", "Made the organisation."), summaries(auditOf(other.admin, other.slug)))
    }

    @Test
    fun `It is asked for a page at a time from the latest back`() = runBlocking {
        val org = factory.createOrg()
        for (i in 1..5) {
            org.admin.postJson("/t/${org.slug}/Units", jsonOf("name" to "Unit $i")).ensureSuccess()
        }

        val first = auditOf(org.admin, org.slug, "?limit=2")
        val second = auditOf(org.admin, org.slug, "?limit=2&before=${escape(first.last().str("at")!!)}")
        val third = auditOf(org.admin, org.slug, "?limit=2&before=${escape(second.last().str("at")!!)}")

        assertEquals(listOf("Added the unit Unit 5.", "Added the unit Unit 4."), summaries(first))
        assertEquals(listOf("Added the unit Unit 3.", "Added the unit Unit 2."), summaries(second))
        assertEquals(listOf("Added the unit Unit 1.", "Made the organisation."), summaries(third))
        assertEquals(1, auditOf(org.admin, org.slug, "?limit=0").size)
    }

    @Test
    fun `A page is never more than 200 however many are asked for`() = runBlocking {
        val org = factory.createOrg()
        val start = Instant.now().minus(1, ChronoUnit.DAYS)
        factory.db.insertAll(
            AuditEntries,
            (0 until 210).map { i ->
                AuditEntry(id = UUID.randomUUID(), tenantId = org.tenantId, action = "unit.created", summary = "Added the unit $i.", at = start.plusSeconds(i.toLong()))
            },
        )

        assertEquals(200, auditOf(org.admin, org.slug, "?limit=100000").size)
        assertEquals(50, auditOf(org.admin, org.slug).size)
    }

    @Test
    fun `Whoever runs the system suspending it is written down without an actor`() = runBlocking {
        val org = factory.createOrg()
        val command = SuspendCommandStandIn(TenantSuspensions(factory.db))

        command.suspendTenant(org.slug)
        command.suspendTenant(org.slug)
        command.unsuspendTenant(org.slug)

        val entries = auditOf(org.admin, org.slug)
        assertEquals(listOf("tenant.unsuspended", "tenant.suspended", "tenant.created"), actions(entries))
        // The organisation was made by its founder, and suspended by nobody in it
        assertTrue(entries.take(2).all { it["actor"] is JsonNull })
    }

    @Test
    fun `When somebodys account is erased what they did stays and they are a former member`() = runBlocking {
        val org = factory.createOrg(founderName = "Leaving Founder")
        val (other, _) = org.addMember("Staying Admin", MemberRole.Admin)
        org.admin.postJson("/t/${org.slug}/Units", jsonOf("name" to "Alpha")).ensureSuccess()
        // What is written down has no name of a person in it: it is worked out when it is read
        val written = factory.db.select(AuditEntries, "WHERE TenantId = ?", org.tenantId)
        assertFalse(written.any { it.summary.contains("Leaving", ignoreCase = true) })

        val accountId = factory.accountIdOf(org.admin)
        val clerkUserId = factory.db.queryOne("SELECT ClerkUserId FROM UserAccount WHERE Id = ?", accountId) { it.string(1) }!!
        // The C# test called AccountErasure.EraseAsync, which is the ClerkAccounts slice's service; Clerk's `user.deleted` webhook is what calls it
        val body = """{"type":"user.deleted","data":{"deleted":true,"id":"$clerkUserId","object":"user"},"object":"event"}"""
        val webhook = factory.createClient().post("/webhooks/clerk") {
            contentType(ContentType.Application.Json)
            setBody(body)
            for ((name, value) in ClerkTestIssuer.webhookHeaders("msg_${UUID.randomUUID().toString().replace("-", "")}", body)) header(name, value)
        }
        webhook.assertStatus(HttpStatusCode.OK)

        val entries = auditOf(other, org.slug)
        assertEquals(2, entries.size)
        assertTrue(entries.all { it["actor"].str("displayName") == "Former member" })
        assertEquals("Added the unit Alpha.", entries[0].str("summary"))
    }
}
