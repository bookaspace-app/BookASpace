package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.TestOrg
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import app.bookaspace.fbs.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** What is written down of people: an organisation being made, and them joining, being let in, changed and removed. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuditPeopleTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun auditOf(client: HttpClient, slug: String): List<JsonElement> {
        val response = client.get("/t/$slug/Audit")
        response.assertStatus(HttpStatusCode.OK)
        return response.json().jsonArray.toList()
    }

    private fun actions(entries: List<JsonElement>): List<String> = entries.map { it.jsonObject.getValue("action").jsonPrimitive.content }

    private fun nameOf(entry: JsonElement, property: String): String? =
        entry.jsonObject.getValue(property).let { if (it is JsonObject) it.getValue("displayName").jsonPrimitive.content else null }

    private fun targetName(entry: JsonElement): String? = nameOf(entry, "target")

    private fun actorName(entry: JsonElement): String? = nameOf(entry, "actor")

    private fun quoted(value: String?): String = if (value == null) "null" else "\"" + value + "\""

    /** Changes somebody as an admin does from the page for people: all of them is sent, with what is to change changed. */
    private suspend fun change(org: TestOrg, memberId: UUID, edit: (MutableMap<String, String?>) -> Unit = {}): HttpResponse {
        val list = org.admin.get("/t/${org.slug}/Members?includeRemoved=true").json().jsonArray.single { it.jsonObject.getValue("id").jsonPrimitive.content == memberId.toString() }.jsonObject

        fun text(name: String): String? = list.getValue(name).let { if (it is JsonNull) null else it.jsonPrimitive.content }
        val body =
            linkedMapOf<String, String?>(
                "displayName" to text("displayName"),
                "phone" to (text("phone") ?: ""),
                "unitId" to text("unitId"),
                "role" to text("role"),
                "notificationScope" to text("notificationScope"),
                "membership" to "In",
            )
        edit(body)
        return org.admin.putJson("/t/${org.slug}/Members/$memberId", "{" + body.entries.joinToString(",") { "\"${it.key}\":${quoted(it.value)}" } + "}")
    }

    private suspend fun join(org: TestOrg, name: String): Pair<HttpClient, UUID> {
        val token = org.admin.postJson("/t/${org.slug}/Invites", "{}").json().jsonObject.getValue("token").jsonPrimitive.content
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), name)
        client.postJson("/Invites/$token/Accept", "{}").assertStatus(HttpStatusCode.OK)
        val accountId = factory.accountIdOf(client)
        return client to factory.db.queryOne("SELECT Id FROM TenantMember WHERE TenantId = ? AND UserId = ?", org.tenantId, accountId) { it.uuid(1) }!!
    }

    @Test
    fun `Making an organisation is written down as done by its founder`() = runBlocking {
        val org = factory.createOrg(founderName = "Founder Name")

        val entries = auditOf(org.admin, org.slug)

        assertEquals(listOf("tenant.created"), actions(entries))
        assertEquals("Founder Name", actorName(entries[0]))
        assertEquals("Made the organisation.", entries[0].jsonObject.getValue("summary").jsonPrimitive.content)
    }

    @Test
    fun `Somebody joining being let in changed removed and let back in are each written down`() = runBlocking {
        val org = factory.createOrg(founderName = "Founder Name")
        val unit = org.addUnit("Alpha")
        val (_, joiner) = join(org, "Joiner Name")

        change(org, joiner).assertStatus(HttpStatusCode.OK)
        change(org, joiner) { it["role"] = "Admin"; it["unitId"] = unit.toString() }.assertStatus(HttpStatusCode.OK)
        change(org, joiner) { it["displayName"] = "New Name"; it["notificationScope"] = "All" }.assertStatus(HttpStatusCode.OK)
        change(org, joiner) { it["role"] = "Member"; it["membership"] = "Removed" }.assertStatus(HttpStatusCode.OK)
        change(org, joiner).assertStatus(HttpStatusCode.OK)

        val entries = auditOf(org.admin, org.slug)

        assertEquals(
            "member.let_back_in, member.removed, member.changed, member.made_admin, member.let_in, member.joined, invite.created, tenant.created",
            actions(entries).joinToString(", "),
        )
        val summaries = entries.map { it.jsonObject.getValue("summary").jsonPrimitive.content }
        assertEquals(
            listOf(
                "Let a person back in.",
                "Removed a person. Made them a member.",
                "Changed their name, whose bookings they are told about.",
                "Made them an admin. Changed their unit.",
                "Let a person in.",
                "Joined with an invite link, and is waiting to be let in.",
                "Made an invite link to join as a member, for 7 days and up to 10 people.",
                "Made the organisation.",
            ),
            summaries,
        )

        // Who did it, and to whom: as they are named now, which after being renamed is not what they joined as, and the summaries have no name in them
        assertEquals("New Name", actorName(entries[5]))
        assertEquals("New Name", targetName(entries[5]))
        assertEquals("Founder Name", actorName(entries[4]))
        assertEquals("New Name", targetName(entries[0]))
        assertFalse(summaries.any { it.contains("Name") })
    }

    @Test
    fun `Somebody waiting who is turned away and somebody added by phone are written down and a change of nothing is not`() = runBlocking {
        val org = factory.createOrg()
        val (_, waiting) = join(org, "Waiting Person")
        val added = org.admin.postJson("/t/${org.slug}/Members", """{"displayName":"Added Person","phone":"+6590000001"}""")
        val addedId = UUID.fromString(added.json().jsonObject.getValue("id").jsonPrimitive.content)
        val before = auditOf(org.admin, org.slug).size

        // Saved as it was: nothing was done
        change(org, addedId).assertStatus(HttpStatusCode.OK)
        assertEquals(before, auditOf(org.admin, org.slug).size)

        change(org, waiting) { it["membership"] = "Removed" }.assertStatus(HttpStatusCode.OK)

        val entries = auditOf(org.admin, org.slug)
        assertEquals(before + 1, entries.size)
        assertEquals("member.turned_away", entries[0].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals("Waiting Person", targetName(entries[0]))
        val addedEntry = entries.single { it.jsonObject.getValue("action").jsonPrimitive.content == "member.added" }
        assertEquals("Added Person", targetName(addedEntry))
        assertEquals("Added a person by their phone number.", addedEntry.jsonObject.getValue("summary").jsonPrimitive.content)
    }

    @Test
    fun `A change that is refused writes nothing`() = runBlocking {
        val org = factory.createOrg()
        val adminId = factory.db.queryOne("SELECT Id FROM TenantMember WHERE TenantId = ?", org.tenantId) { it.uuid(1) }!!
        val before = auditOf(org.admin, org.slug).size

        // The only admin can't be made a member
        val refused = change(org, adminId) { it["role"] = "Member" }

        refused.assertStatus(HttpStatusCode.Conflict)
        assertEquals(before, auditOf(org.admin, org.slug).size)
    }
}
