package app.bookaspace.platform

import app.bookaspace.config.ConnectionString
import app.bookaspace.data.Database
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.tenants.CalendarConnection
import app.bookaspace.tenants.CalendarConnectionStatus
import app.bookaspace.outbox.OutboxStatus
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.ClerkTestIssuer
import app.bookaspace.testing.MetricsRecorder
import app.bookaspace.testing.SigningKey
import app.bookaspace.testing.TestDatabase
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.security.KeyPairGenerator
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance

/**
 * What is counted and timed for whoever looks after the system, seen the way an exporter sees it: that the things worth
 * watching are counted when they happen, only when they happen, and by tags that are ours and few.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MetricsTests {
    private val metrics = MetricsRecorder()

    /** One unit an organisation, and one organisation an hour each. */
    private val factory =
        ClerkApiFactory(metrics.metrics).also {
            it.useSetting("Limits:MaxTeams", "1")
            it.useSetting("RateLimits:Limits:create-organization:PermitLimit", "1")
            it.useSetting("RateLimits:Limits:create-organization:WindowSeconds", "3600")
        }

    @AfterAll
    fun close() {
        factory.close()
        metrics.close()
    }

    /** What the C# test did by making a recorder at its start: only what happens from here on is asked about. */
    @BeforeEach
    fun start() = metrics.mark()

    private fun sum(instrument: String, vararg tags: Pair<String, String>): Double = metrics.sum(instrument, *tags)

    private fun at(daysAhead: Int, hour: Int): String {
        val day = LocalDate.now(ZoneId.of("Asia/Singapore")).plusDays(daysAhead.toLong())
        return day.atTime(hour, 0).atOffset(ZoneOffset.ofHours(8)).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx"))
    }

    private fun book(facilityId: UUID, start: String, end: String) =
        """{"conduct":"Lesson","slots":[{"facilityId":"$facilityId","startDateTime":"$start","endDateTime":"$end"}]}"""

    private suspend fun getWithToken(token: String?, path: String = "/Me"): HttpResponse =
        factory.createClient().get(path) { if (token != null) header(HttpHeaders.Authorization, "Bearer $token") }

    @Test
    fun `Signing in for the first time and making an organisation are counted and being refused is not`() = runBlocking {
        metrics.mark()

        val org = factory.createOrg()

        assertEquals(1.0, sum("bookaspace.accounts.created"))
        assertEquals(1.0, sum("bookaspace.tenants.created"))

        // Somebody else, wanting the same address
        val other = factory.clientFor(ClerkApiFactory.newUserId())
        val taken = other.postJson("/Tenants", """{"name":"Again","slug":"${org.slug}"}""")

        taken.assertStatus(HttpStatusCode.Conflict)
        assertEquals(2.0, sum("bookaspace.accounts.created"))
        assertEquals(1.0, sum("bookaspace.tenants.created"))

        // Being somebody who is known already is not being new
        other.get("/Me")
        assertEquals(2.0, sum("bookaspace.accounts.created"))
    }

    @Test
    fun `Using an invite link is counted by what came of it`() = runBlocking {
        val org = factory.createOrg()

        suspend fun requireApproval(require: Boolean) =
            org.admin.putJson(
                "/t/${org.slug}/Settings",
                """{"name":"Test Org","timeZone":"Asia/Singapore","defaultCountryCode":"65","slotMinutes":30,"requireApproval":$require}""",
            )
        assertTrue(requireApproval(false).status.value in 200..299)

        suspend fun invite(maxUses: Int): String {
            val response = org.admin.postJson("/t/${org.slug}/Invites", """{"maxUses":$maxUses}""")
            response.assertStatus(HttpStatusCode.Created)
            return response.json().jsonObject.getValue("token").jsonPrimitive.content
        }

        val once = invite(1)
        val first = factory.clientFor(ClerkApiFactory.newUserId())
        val second = factory.clientFor(ClerkApiFactory.newUserId())
        metrics.mark()

        first.postJson("/Invites/$once/Accept", "{}").assertStatus(HttpStatusCode.OK)
        assertEquals(1.0, sum("bookaspace.invites.used", "outcome" to "joined"))

        // In already, so nothing is used
        first.postJson("/Invites/$once/Accept", "{}").assertStatus(HttpStatusCode.OK)
        assertEquals(1.0, sum("bookaspace.invites.used", "outcome" to "already_in"))

        // Somebody else, with the only use gone
        second.postJson("/Invites/$once/Accept", "{}").assertStatus(HttpStatusCode.NotFound)
        assertEquals(1.0, sum("bookaspace.invites.used", "outcome" to "unusable"))

        // A link that was never made
        second.postJson("/Invites/${UUID.randomUUID().toString().replace("-", "")}/Accept", "{}").assertStatus(HttpStatusCode.NotFound)
        assertEquals(1.0, sum("bookaspace.invites.used", "outcome" to "not_found"))

        // Waiting for an admin
        assertTrue(requireApproval(true).status.value in 200..299)
        val approval = invite(5)
        second.postJson("/Invites/$approval/Accept", "{}").assertStatus(HttpStatusCode.OK)

        assertEquals(1.0, sum("bookaspace.invites.used", "outcome" to "waiting"))
        assertEquals(5.0, sum("bookaspace.invites.used"))
    }

    @Test
    fun `Bookings made changed and cancelled are counted and so are the ones refused because the time is taken`() = runBlocking {
        val org = factory.createOrg()
        val facility = org.addFacility("Hall")
        metrics.mark()

        val made = org.admin.postJson("/t/${org.slug}/Bookings", book(facility, at(3, 9), at(3, 11)))
        made.assertStatus(HttpStatusCode.Created)
        val id = made.json().jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content
        assertEquals(1.0, sum("bookaspace.bookings.made"))

        // Somebody else has it: not made, and said so
        val clash = org.admin.postJson("/t/${org.slug}/Bookings", book(facility, at(3, 10), at(3, 12)))
        clash.assertStatus(HttpStatusCode.Conflict)
        assertEquals(1.0, sum("bookaspace.bookings.made"))
        assertEquals(1.0, sum("bookaspace.bookings.clashes"))

        // Moved onto the same time as another
        val other = org.admin.postJson("/t/${org.slug}/Bookings", book(facility, at(4, 9), at(4, 11)))
        val otherId = other.json().jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content
        val moved = org.admin.putJson("/t/${org.slug}/Bookings/$otherId", """{"conduct":"Moved","startDateTime":"${at(3, 9)}","endDateTime":"${at(3, 11)}"}""")
        moved.assertStatus(HttpStatusCode.Conflict)
        assertEquals(2.0, sum("bookaspace.bookings.clashes"))
        assertEquals(0.0, sum("bookaspace.bookings.changed"))

        org.admin.putJson("/t/${org.slug}/Bookings/$id", """{"conduct":"Changed"}""").assertStatus(HttpStatusCode.OK)
        assertEquals(1.0, sum("bookaspace.bookings.changed"))

        org.admin.deleteIt("/t/${org.slug}/Bookings/$id").assertStatus(HttpStatusCode.NoContent)
        assertEquals(1.0, sum("bookaspace.bookings.cancelled"))

        // Every slot of a booking is a booking, as that is what is stored and what a limit counts
        val slots = listOf(5, 6, 7).joinToString(",") { days -> """{"facilityId":"$facility","startDateTime":"${at(days, 9)}","endDateTime":"${at(days, 10)}"}""" }
        val several = org.admin.postJson("/t/${org.slug}/Bookings", """{"conduct":"Series","slots":[$slots]}""")
        several.assertStatus(HttpStatusCode.Created)
        assertEquals(5.0, sum("bookaspace.bookings.made"))
    }

    @Test
    fun `An organisation at a limit is counted by which limit`() = runBlocking {
        val org = factory.createOrg()
        metrics.mark()

        org.admin.postJson("/t/${org.slug}/Teams", """{"name":"Alpha"}""").assertStatus(HttpStatusCode.Created)
        assertEquals(0.0, sum("bookaspace.quota.refusals"))

        org.admin.postJson("/t/${org.slug}/Teams", """{"name":"Bravo"}""").assertStatus(HttpStatusCode.Forbidden)
        org.admin.postJson("/t/${org.slug}/Teams", """{"name":"Charlie"}""").assertStatus(HttpStatusCode.Forbidden)

        assertEquals(2.0, sum("bookaspace.quota.refusals", "limit" to "team-limit"))
        assertEquals(2.0, sum("bookaspace.quota.refusals"))
    }

    @Test
    fun `Session tokens that are refused are counted by why and having none is not counted`() = runBlocking {
        val clerk = factory.clerk
        metrics.mark()

        suspend fun refused(token: String?) = getWithToken(token).assertStatus(HttpStatusCode.Unauthorized)

        refused(null)
        assertEquals(0.0, sum("bookaspace.auth.failures"))

        refused(clerk.token("user_a", validFor = Duration.ofMinutes(-5)))
        assertEquals(1.0, sum("bookaspace.auth.failures", "reason" to "expired"))

        refused(clerk.token("user_b", signWith = ClerkTestIssuer.anotherKey()))
        assertEquals(1.0, sum("bookaspace.auth.failures", "reason" to "signature"))

        // A key that isn't one of Clerk's
        refused(clerk.token("user_c", signWith = SigningKey.Rsa(KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair(), "somebody-elses")))
        assertEquals(1.0, sum("bookaspace.auth.failures", "reason" to "unknown_key"))

        refused(clerk.token("user_d", issuer = "https://someone-else.example"))
        assertEquals(1.0, sum("bookaspace.auth.failures", "reason" to "issuer"))

        refused(clerk.token("user_e", authorizedParty = "https://another-app.example"))
        refused(clerk.token("user_f", authorizedParty = null))
        assertEquals(2.0, sum("bookaspace.auth.failures", "reason" to "azp"))

        refused("not.a.token")
        assertEquals(1.0, sum("bookaspace.auth.failures", "reason" to "invalid"))
        assertEquals(7.0, sum("bookaspace.auth.failures"))

        // And one that is good is nothing to count
        getWithToken(clerk.token(ClerkApiFactory.newUserId())).assertStatus(HttpStatusCode.OK)
        assertEquals(7.0, sum("bookaspace.auth.failures"))
    }

    @Test
    fun `Webhooks are counted by their type and whether they were accepted and what is sent cannot make up a type`() = runBlocking {
        val known = factory.clientFor(ClerkApiFactory.newUserId(), "Known")
        val accountId = factory.accountIdOf(known)
        val clerkUserId = factory.db.queryOne("SELECT ClerkUserId FROM UserAccount WHERE Id = ?", accountId) { it.string(1) }!!
        metrics.mark()

        suspend fun send(body: String, secret: String? = null): HttpStatusCode =
            factory.createClient().post("/webhooks/clerk") {
                contentType(ContentType.Application.Json)
                setBody(body)
                for ((name, value) in ClerkTestIssuer.webhookHeaders("msg_${UUID.randomUUID().toString().replace("-", "")}", body, secret = secret)) header(name, value)
            }.status

        assertEquals(HttpStatusCode.OK, send("""{"type":"user.created","data":{"id":"user_x"}}"""))
        assertEquals(1.0, sum("bookaspace.webhooks.received", "type" to "user.created", "result" to "accepted"))

        // Whatever type it says, so long as it is signed, is one line
        assertEquals(HttpStatusCode.OK, send("""{"type":"whatever.somebody.made.up","data":{}}"""))
        assertEquals(HttpStatusCode.OK, send("""{"type":"another.made.up.one","data":{}}"""))
        assertEquals(2.0, sum("bookaspace.webhooks.received", "type" to "other", "result" to "accepted"))

        // Not signed with our secret: not what it says it is, so its type is not counted
        val forged = "whsec_" + Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        assertEquals(HttpStatusCode.Unauthorized, send("""{"type":"user.deleted","data":{"id":"user_x"}}""", forged))
        assertEquals(1.0, sum("bookaspace.webhooks.received", "type" to "unknown", "result" to "invalid_signature"))
        assertEquals(0.0, sum("bookaspace.accounts.erased"))

        // A deletion of somebody there is nothing of is accepted, and nothing was erased
        assertEquals(HttpStatusCode.OK, send("""{"type":"user.deleted","data":{"id":"user_never_seen"}}"""))
        assertEquals(0.0, sum("bookaspace.accounts.erased"))

        assertEquals(HttpStatusCode.OK, send("""{"type":"user.deleted","data":{"id":"$clerkUserId"}}"""))
        assertEquals(1.0, sum("bookaspace.accounts.erased"))
        assertEquals(2.0, sum("bookaspace.webhooks.received", "type" to "user.deleted", "result" to "accepted"))

        // And once more: it is not erased twice
        assertEquals(HttpStatusCode.OK, send("""{"type":"user.deleted","data":{"id":"$clerkUserId"}}"""))
        assertEquals(1.0, sum("bookaspace.accounts.erased"))
    }

    @Test
    fun `Requests refused for being too many are counted by which limit`() = runBlocking {
        val person = factory.clientFor(ClerkApiFactory.newUserId())
        metrics.mark()

        // Bad, so nothing is made, but it is a go
        person.postJson("/Tenants", """{"name":"x","slug":"!"}""")
        assertEquals(0.0, sum("bookaspace.rate_limit.rejections"))

        val refused = person.postJson("/Tenants", """{"name":"x","slug":"!"}""")

        refused.assertStatus(HttpStatusCode.TooManyRequests)
        assertEquals(1.0, sum("bookaspace.rate_limit.rejections", "policy" to "create-organization"))
    }

    @Test
    fun `Database statements are timed by what kind they are and the ones that fail are counted`() = runBlocking {
        metrics.mark()
        val db = TestDatabase.shared().connect(metrics.metrics)

        factory.createOrg()

        assertTrue(metrics.recorded("bookaspace.db.query.duration", "operation" to "select") > 0)
        assertTrue(metrics.recorded("bookaspace.db.query.duration", "operation" to "insert") > 0)
        val range = assertNotNull(metrics.range("bookaspace.db.query.duration"))
        assertTrue(range.start >= 0 && range.endInclusive < 60, "Timed at $range seconds")
        assertEquals(0.0, sum("bookaspace.db.query.errors"))

        // What the table is called is not in what is counted
        assertFails { db.query("SELECT * FROM ThereIsNoSuchTable") { it.int(1) } }
        assertEquals(1.0, sum("bookaspace.db.query.errors", "operation" to "select"))
        assertFails { db.execute("DROP TABLE ThereIsNoSuchTable") }
        assertEquals(1.0, sum("bookaspace.db.query.errors", "operation" to "other"))
        assertFalse(metrics.tagValues("bookaspace.db.query.errors").any { it.contains("ThereIsNoSuchTable") })
    }

    @Test
    fun `What is waiting and how many there are is read from the database for the gauges`() = runBlocking {
        metrics.mark()
        val db = factory.db
        val gauges = factory.app.core.slices.platform.databaseGauges
        val type = "test.gauges.${UUID.randomUUID().toString().replace("-", "")}"

        class Look(val tenants: Map<String, Double>, val members: Map<String, Double>, val calendars: Map<String, Double>, val held: Double)

        suspend fun look(): Look {
            gauges.refresh(db)
            return Look(metrics.observe("bookaspace.tenants", "status"), metrics.observe("bookaspace.members", "status"), metrics.observe("bookaspace.calendar.connections", "status"), metrics.observe("bookaspace.outbox.held") ?: 0.0)
        }

        val before = look()
        // Every state is there, even those with none, so a line doesn't disappear
        assertEquals(setOf("Active", "Suspended", "PendingDeletion"), before.tenants.keys)
        assertEquals(CalendarConnectionStatus.entries.map { it.name }.toSet(), before.calendars.keys)

        val active = factory.createOrg()
        val suspended = factory.createOrg()
        val repos = factory.repos
        repos.tenants.save(repos.tenants.find(suspended.tenantId)!!.copy(status = TenantStatus.Suspended))
        repos.tenants.saveCalendarConnection(CalendarConnection(active.tenantId, "somebody@example.com", CalendarConnectionStatus.Failed, createdAt = Instant.now()))

        // Two waiting for an active organisation, one of which is late; one for a suspended one; and two that were given up on
        val now = Instant.now()
        fun message(tenantId: UUID, status: OutboxStatus = OutboxStatus.Pending, due: Instant = now) =
            OutboxMessage(UUID.randomUUID(), tenantId, type, buildJsonObject { }, status = status, nextAttemptAt = due, createdAt = now)
        repos.outbox.add(message(active.tenantId))
        repos.outbox.add(message(active.tenantId, due = now.minus(Duration.ofMinutes(2))))
        repos.outbox.add(message(suspended.tenantId))
        repeat(2) { repos.outbox.add(message(active.tenantId, OutboxStatus.Dead)) }

        val after = look()

        assertEquals(1.0, after.tenants.getValue("Active") - before.tenants.getValue("Active"))
        assertEquals(1.0, after.tenants.getValue("Suspended") - before.tenants.getValue("Suspended"))
        assertEquals(2.0, after.members.getValue("Active") - before.members.getValue("Active"))
        assertEquals(1.0, after.calendars.getValue("Failed") - before.calendars.getValue("Failed"))
        assertEquals(1.0, after.held - before.held)
        // What is held for a suspended organisation is not late, and what was given up on is not waiting
        assertEquals(2.0, metrics.observe("bookaspace.outbox.pending", "type").getValue(type))
        assertEquals(2.0, metrics.observe("bookaspace.outbox.dead", "type").getValue(type))
        val age = metrics.observe("bookaspace.outbox.oldest_due.age", "type").getValue(type)
        assertTrue(age >= 120, "The oldest was $age seconds old")
        assertTrue(age < 300, "The oldest was $age seconds old")
    }

    @Test
    fun `The gauges keep the last look when the database cannot be reached`() = runBlocking {
        metrics.mark()
        val gauges = factory.app.core.slices.platform.databaseGauges
        gauges.refresh(factory.db)
        val before = metrics.observe("bookaspace.tenants", "status")

        Database(ConnectionString.parse("Server=127.0.0.1;Port=1;Database=none;User=none;Password=none;Connection Timeout=1"), BookASpaceMetrics.noop()).use { unreachable ->
            assertFails { gauges.refresh(unreachable) }
        }

        assertEquals(before, metrics.observe("bookaspace.tenants", "status"))
    }
}
