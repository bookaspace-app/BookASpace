package app.bookaspace.mcp

import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.testing.BookingTimes
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.ClerkTestIssuer
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.TestOrg
import app.bookaspace.testing.json
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What AI assistants connect to: who is let in, the two versions of the protocol that clients speak, and what the tools do as the person they act for. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class McpTests {
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun send(token: String?, body: JsonObject, vararg headers: Pair<String, String>): HttpResponse = factory.createClient().post("/mcp") {
        if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
        header(HttpHeaders.Accept, "application/json, text/event-stream")
        for ((name, value) in headers) header(name, value)
        contentType(ContentType.Application.Json)
        setBody(body.toString())
    }

    /** A request as the 2026-07-28 version has it: no session, and what the client is in every request. */
    private suspend fun modern(token: String?, method: String, name: String? = null, params: JsonObjectBuilder.() -> Unit = {}): HttpResponse {
        val headers = listOfNotNull("MCP-Protocol-Version" to MODERN, "Mcp-Method" to method, name?.let { "Mcp-Name" to it })
        return send(
            token,
            request(method) {
                if (name != null) put("name", name)
                params()
                putJsonObject("_meta") {
                    put("io.modelcontextprotocol/protocolVersion", MODERN)
                    putJsonObject("io.modelcontextprotocol/clientInfo") {
                        put("name", "test")
                        put("version", "1")
                    }
                    putJsonObject("io.modelcontextprotocol/clientCapabilities") {}
                }
            },
            *headers.toTypedArray(),
        )
    }

    private fun request(method: String, params: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", 1)
        put("method", method)
        putJsonObject("params", params)
    }

    private class Outcome(val refused: Boolean, val text: String, val content: JsonObject?)

    /** Runs a tool as the person with the Clerk user ID, in [org] if it is given. */
    private suspend fun call(userId: String, tool: String, org: TestOrg?, arguments: JsonObjectBuilder.() -> Unit): Outcome {
        val response =
            modern(factory.clerk.accessToken(userId), "tools/call", tool) {
                putJsonObject("arguments") {
                    if (org != null) put("organization", org.slug)
                    arguments()
                }
            }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val result = response.json().jsonObject.getValue("result").jsonObject
        return Outcome(
            result["isError"]?.jsonPrimitive?.boolean ?: false,
            result.getValue("content").jsonArray.single().jsonObject.text("text"),
            result["structuredContent"]?.jsonObject,
        )
    }

    private suspend fun done(userId: String, tool: String, org: TestOrg? = null, arguments: JsonObjectBuilder.() -> Unit = {}): JsonObject {
        val outcome = call(userId, tool, org, arguments)
        assertFalse(outcome.refused, outcome.text)
        return outcome.content!!
    }

    private suspend fun refused(userId: String, tool: String, org: TestOrg? = null, arguments: JsonObjectBuilder.() -> Unit = {}): String {
        val outcome = call(userId, tool, org, arguments)
        assertTrue(outcome.refused, outcome.text)
        assertNull(outcome.content)
        return outcome.text
    }

    private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

    private fun JsonObject.list(name: String): List<JsonObject> = getValue(name).jsonArray.map { it.jsonObject }

    /** Somebody in the organisation, who is known here by their Clerk user ID. */
    private suspend fun TestOrg.person(status: MemberStatus = MemberStatus.Active, teamId: UUID? = null): String {
        val userId = ClerkApiFactory.newUserId()
        val accountId = factory.accountIdOf(factory.clientFor(userId, "A Person"))
        factory.repos.members.insert(
            Member(id = UUID.randomUUID(), tenantId = tenantId, accountId = accountId, displayName = "A Person", role = MemberRole.Member, status = status, teamId = teamId),
        )
        return userId
    }

    private fun JsonObjectBuilder.slot(facility: UUID, day: Int, from: Int, to: Int) = putJsonArray("slots") {
        add(
            buildJsonObject {
                put("facilityId", facility.toString())
                put("startDateTime", at(day, from))
                put("endDateTime", at(day, to))
            },
        )
    }

    private fun at(day: Int, hour: Int): String = BookingTimes.json(BookingTimes.midnight(day).plusHours(hour.toLong()))

    private suspend fun book(userId: String, org: TestOrg, facility: UUID, day: Int = 2, from: Int = 9, to: Int = 10): JsonObject = done(userId, "create_bookings", org) {
        put("title", "Practice")
        put("description", "Bring water")
        put("contactName", "Sam")
        slot(facility, day, from, to)
    }.list("bookings").single()

    // Who is let in

    @Test
    fun `Without a token it says where to sign in, and that says it is Clerk`() = runBlocking {
        for (method in listOf("initialize", "server/discover", "tools/list", "tools/call")) {
            val response = send(null, request(method) {})
            assertEquals(HttpStatusCode.Unauthorized, response.status, method)
            assertEquals("Bearer resource_metadata=\"$METADATA_URL\", scope=\"profile\"", response.headers[HttpHeaders.WWWAuthenticate])
        }
        assertEquals(HttpStatusCode.Unauthorized, factory.createClient().get("/mcp").status)

        val metadata = factory.createClient().get(METADATA_URL.substringAfter("127.0.0.1"))

        assertEquals(HttpStatusCode.OK, metadata.status)
        val said = metadata.json().jsonObject
        assertEquals(ClerkTestIssuer.MCP_URL, said.text("resource"))
        assertEquals(listOf(ClerkTestIssuer.ISSUER), said.getValue("authorization_servers").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `Only an access token from Clerk for this address is accepted`() = runBlocking {
        val clerk = factory.clerk
        val refused =
            mapOf(
                "a session token of the web app" to clerk.token("user_mcp_no"),
                "a session token for this address" to clerk.token("user_mcp_no", audience = ClerkTestIssuer.MCP_URL),
                "for another address" to clerk.accessToken("user_mcp_no", audience = "https://another.example/mcp"),
                "for no address" to clerk.accessToken("user_mcp_no", audience = null),
                "expired" to clerk.accessToken("user_mcp_no", validFor = Duration.ofMinutes(-5)),
                "signed by someone else" to clerk.accessToken("user_mcp_no", signWith = ClerkTestIssuer.anotherKey()),
                "from another issuer" to clerk.accessToken("user_mcp_no", issuer = "https://someone-else.example"),
                "not signed" to clerk.token("user_mcp_no", algorithm = "none", type = "at+jwt", audience = ClerkTestIssuer.MCP_URL),
                "not a token" to "not.a.token",
            )

        for ((what, token) in refused) {
            val response = modern(token, "tools/list")
            assertEquals(HttpStatusCode.Unauthorized, response.status, what)
            assertTrue(response.headers[HttpHeaders.WWWAuthenticate]!!.startsWith("Bearer error=\"invalid_token\", resource_metadata="), what)
        }
        assertNull(factory.repos.accounts.findByClerkUserId("user_mcp_no"))
        assertEquals(HttpStatusCode.OK, modern(clerk.accessToken("user_mcp_yes"), "tools/list").status)
    }

    @Test
    fun `An account that was deleted is not let in`() = runBlocking {
        val token = factory.clerk.accessToken("user_mcp_gone")
        assertEquals(HttpStatusCode.OK, modern(token, "tools/list").status)
        val account = factory.repos.accounts.findByClerkUserId("user_mcp_gone")!!
        factory.repos.accounts.save(account.copy(deletedAt = Instant.now()))

        assertEquals(HttpStatusCode.Unauthorized, modern(token, "tools/list").status)
    }

    @Test
    fun `An assistant does not change the name of the person it acts for`() = runBlocking {
        val userId = ClerkApiFactory.newUserId()
        factory.clientFor(userId, "Their Name").get("/me")

        modern(factory.clerk.accessToken(userId), "tools/list")

        assertEquals("Their Name", factory.repos.accounts.findByClerkUserId(userId)!!.name)
    }

    @Test
    fun `A page of another site can't use it, and neither can one that made its name lead here`() = runBlocking {
        val token = factory.clerk.accessToken("user_mcp_browser")

        assertEquals(HttpStatusCode.Forbidden, send(token, request("tools/list") {}, HttpHeaders.Origin to "https://evil.example").status)
        assertEquals(HttpStatusCode.Forbidden, send(token, request("tools/list") {}, HttpHeaders.Host to "evil.example", HttpHeaders.Origin to "http://evil.example").status)
    }

    @Test
    fun `It is not there unless it has an address`() = runBlocking {
        DatabaseApiFactory().use { plain ->
            assertEquals(HttpStatusCode.NotFound, plain.createClient().post("/mcp").status)
            assertEquals(HttpStatusCode.NotFound, plain.createClient().get("/.well-known/oauth-protected-resource/mcp").status)
        }
    }

    // The protocol

    @Test
    fun `A client of the latest version discovers it and lists the tools`() = runBlocking {
        val token = factory.clerk.accessToken("user_mcp_modern")

        val discovered = modern(token, "server/discover").json().jsonObject.getValue("result").jsonObject
        assertTrue(MODERN in discovered.getValue("supportedVersions").jsonArray.map { it.jsonPrimitive.content }, discovered.toString())

        val tools = modern(token, "tools/list").json().jsonObject.getValue("result").jsonObject.list("tools")
        assertEquals(TOOLS, tools.map { it.text("name") })
        for (tool in tools) {
            assertEquals("object", tool.getValue("inputSchema").jsonObject.text("type"))
            assertNotNull(tool.getValue("annotations").jsonObject["readOnlyHint"], tool.text("name"))
        }
    }

    @Test
    fun `What a tool takes is described from what it reads`() = runBlocking {
        val tools = modern(factory.clerk.accessToken("user_mcp_schemas"), "tools/list").json().jsonObject.getValue("result").jsonObject.list("tools")
        val schemas = tools.associate { it.text("name") to it.getValue("inputSchema").jsonObject }
        fun JsonObject.required() = this["required"]?.jsonArray?.map { it.jsonPrimitive.content }

        assertEquals(null, schemas.getValue("list_organizations").required())
        assertEquals(listOf("organization"), schemas.getValue("list_bookings").required())
        assertEquals(listOf("organization", "bookingId"), schemas.getValue("update_booking").required())

        val slot = schemas.getValue("create_bookings").getValue("properties").jsonObject.getValue("slots").jsonObject.getValue("items").jsonObject
        assertEquals(listOf("facilityId", "startDateTime", "endDateTime"), slot.required())
        val slotProperties = slot.getValue("properties").jsonObject
        assertEquals("uuid", slotProperties.getValue("facilityId").jsonObject.text("format"))
        assertEquals("date-time", slotProperties.getValue("startDateTime").jsonObject.text("format"))

        // Null is not offered: it would look like a way to clear something, and it leaves it as it is
        for ((name, property) in schemas.values.flatMap { it.getValue("properties").jsonObject.entries }) {
            assertTrue(property.jsonObject.getValue("type") is JsonPrimitive, name)
            assertTrue(property.jsonObject.text("description").isNotEmpty(), name)
        }
    }

    @Test
    fun `A client of an earlier version connects the way it knows, and gets no nulls`() = runBlocking {
        val token = factory.clerk.accessToken("user_mcp_earlier")

        val hello =
            send(
                token,
                request("initialize") {
                    put("protocolVersion", EARLIER)
                    putJsonObject("capabilities") {}
                    putJsonObject("clientInfo") {
                        put("name", "test")
                        put("version", "1")
                    }
                },
            )
        assertEquals(HttpStatusCode.OK, hello.status, hello.bodyAsText())
        assertEquals(EARLIER, hello.json().jsonObject.getValue("result").jsonObject.text("protocolVersion"))
        assertFalse(hello.bodyAsText().contains(":null"), hello.bodyAsText())

        val listed = send(token, request("tools/list") {}, "MCP-Protocol-Version" to EARLIER)
        assertEquals(TOOLS, listed.json().jsonObject.getValue("result").jsonObject.list("tools").map { it.text("name") })
        assertFalse(listed.bodyAsText().contains(":null"), listed.bodyAsText())

        val called = send(token, request("tools/call") { put("name", "list_organizations") }, "MCP-Protocol-Version" to EARLIER)
        assertEquals(0, called.json().jsonObject.getValue("result").jsonObject.getValue("structuredContent").jsonObject.list("organizations").size)
    }

    // The tools

    @Test
    fun `Somebody sees their organisations and what they can book`() = runBlocking {
        val org = factory.createOrg(orgName = "Tennis Club")
        val waiting = factory.createOrg(orgName = "Zoo")
        val team = org.addTeam("Others")
        org.addFacility("Court")
        org.addFacility("Theirs", availableToAll = false, team)
        val person = org.person()
        val account = factory.repos.accounts.findByClerkUserId(person)!!
        factory.repos.members.insert(Member(id = UUID.randomUUID(), tenantId = waiting.tenantId, accountId = account.id, displayName = "P", status = MemberStatus.Pending))

        val organizations = done(person, "list_organizations").list("organizations")

        assertEquals(listOf(org.slug, waiting.slug), organizations.map { it.text("slug") })
        assertEquals(listOf("true", "false"), organizations.map { it.text("canUse") })
        assertEquals("Asia/Singapore", organizations.first().text("timeZone"))
        assertEquals("30", organizations.first().text("slotMinutes"))
        assertEquals(listOf("Court"), done(person, "list_facilities", org).list("facilities").map { it.text("name") })
    }

    @Test
    fun `Somebody books, changes and cancels, and it is their booking`() = runBlocking {
        val org = factory.createOrg()
        val court = org.addFacility("Court")
        val person = org.person()

        val booking = book(person, org, court)
        val id = booking.text("id")
        assertEquals("A Person", booking.getValue("bookedBy").jsonObject.text("displayName"))
        assertEquals(at(2, 9), booking.text("startDateTime"))

        // What is left out stays as it is, and an empty text clears it
        val renamed = done(person, "update_booking", org) {
            put("bookingId", id)
            put("title", "Match")
            put("contactName", "")
        }
        assertEquals("Match", renamed.text("title"))
        assertEquals("Bring water", renamed.text("description"))
        assertNull(renamed["contactName"])
        assertEquals(at(2, 9), renamed.text("startDateTime"))

        val longer = done(person, "update_booking", org) {
            put("bookingId", id)
            put("endDateTime", at(2, 11))
        }
        assertEquals(at(2, 9) to at(2, 11), longer.text("startDateTime") to longer.text("endDateTime"))
        assertEquals("Match", longer.text("title"))

        assertEquals(listOf(id), done(person, "list_bookings", org) { put("mine", true) }.list("bookings").map { it.text("id") })
        assertEquals("Match", done(person, "get_booking", org) { put("bookingId", id) }.text("title"))

        assertEquals(id, done(person, "cancel_booking", org) { put("bookingId", id) }.text("cancelledBookingId"))
        assertEquals(0, done(person, "list_bookings", org).list("bookings").size)
        assertTrue("booking-unknown" in refused(person, "get_booking", org) { put("bookingId", id) })
    }

    @Test
    fun `The bookings listed are those in the window`() = runBlocking {
        val org = factory.createOrg()
        val court = org.addFacility("Court")
        val hall = org.addFacility("Hall")
        val person = org.person()
        val soon = book(person, org, court, day = 2).text("id")
        val other = book(person, org, hall, day = 3).text("id")
        val late = book(person, org, court, day = 60).text("id")

        suspend fun listed(arguments: JsonObjectBuilder.() -> Unit) = done(person, "list_bookings", org) { arguments() }.list("bookings").map { it.text("id") }

        assertEquals(listOf(soon, other), listed {})
        assertEquals(listOf(soon), listed { put("facilityId", court.toString()) })
        assertEquals(
            listOf(late),
            listed {
                put("from", at(50, 0))
                put("to", at(70, 0))
            },
        )
        assertTrue(
            "window-too-large" in refused(person, "list_bookings", org) {
                put("from", at(0, 0))
                put("to", at(100, 0))
            },
        )
    }

    @Test
    fun `What the API refuses is refused, with the reason`() = runBlocking {
        val org = factory.createOrg()
        val court = org.addFacility("Court")
        val closed = org.addFacility("Closed", availableToAll = false, org.addTeam("Others"))
        val person = org.person()
        val taken = book(person, org, court).text("id")

        suspend fun booking(facility: UUID, day: Int, title: String = "Practice") = refused(person, "create_bookings", org) {
            put("title", title)
            slot(facility, day, 9, 10)
        }

        assertTrue(booking(court, 2).let { "clash" in it && taken in it })
        assertTrue("facility-forbidden" in booking(closed, 3))
        assertTrue("start-past" in booking(court, -1))
        assertTrue("title" in booking(court, 3, title = " "))

        // Somebody else's
        val stranger = org.person()
        assertTrue("not-yours" in refused(stranger, "cancel_booking", org) { put("bookingId", taken) })
        assertTrue(
            "not-yours" in refused(stranger, "update_booking", org) {
                put("bookingId", taken)
                put("title", "Mine")
            },
        )
    }

    @Test
    fun `An organisation somebody is not in looks the same as one that is not there`() = runBlocking {
        val org = factory.createOrg()
        val booking = book(org.person(), org, org.addFacility("Court")).text("id")
        val elsewhere = factory.createOrg()
        val outsider = elsewhere.person()

        for (tool in listOf("list_facilities", "list_bookings")) {
            val there = refused(outsider, tool, org)
            assertEquals(there, refused(outsider, tool) { put("organization", "no-such-place") })
        }
        assertTrue("pending" in refused(org.person(MemberStatus.Pending), "list_bookings", org))
        assertTrue("organization-unknown" in refused(org.person(MemberStatus.Removed), "list_bookings", org))

        // Nor can a booking be reached through an organisation it is not in
        for (tool in listOf("get_booking", "cancel_booking", "update_booking")) {
            assertTrue("booking-unknown" in refused(outsider, tool, elsewhere) { put("bookingId", booking) }, tool)
        }
    }

    @Test
    fun `Arguments that are wrong are refused and not ignored`() = runBlocking {
        val org = factory.createOrg()
        val person = org.person()

        assertTrue("startDate" in refused(person, "list_bookings", org) { put("startDate", at(1, 0)) })
        assertTrue("ISO 8601" in refused(person, "list_bookings", org) { put("from", "tomorrow") })
        assertTrue("arguments" in refused(person, "get_booking", org) { put("bookingId", "12") })
        assertTrue("organization" in refused(person, "list_bookings"))

        // A slot that something was left out of says so, and not that there is no such facility
        val incomplete = refused(person, "create_bookings", org) {
            put("title", "Practice")
            putJsonArray("slots") { add(buildJsonObject { put("startDateTime", at(2, 9)) }) }
        }
        assertTrue("facilityId" in incomplete && "endDateTime" in incomplete, incomplete)
    }

    private companion object {
        const val MODERN = "2026-07-28"
        const val EARLIER = "2025-06-18"
        const val METADATA_URL = "http://127.0.0.1/.well-known/oauth-protected-resource/mcp"
        val TOOLS = listOf("list_organizations", "list_facilities", "list_bookings", "get_booking", "create_bookings", "update_booking", "cancel_booking")
    }
}
