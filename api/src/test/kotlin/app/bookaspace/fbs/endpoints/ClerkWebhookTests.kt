package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.MemberClaimToken
import app.bookaspace.fbs.data.legacy.MemberClaimTokens
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.TelegramLink
import app.bookaspace.fbs.data.legacy.TelegramLinks
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.data.entities.UserAccount
import app.bookaspace.fbs.data.legacy.UserAccounts
import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.legacy.Bookings
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.ClerkTestIssuer
import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.json
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.withCharset
import java.net.URLEncoder
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** What happens to an account when Clerk says it was deleted. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClerkWebhookTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun deleted(clerkUserId: String) = """{"type":"user.deleted","data":{"deleted":true,"id":"$clerkUserId","object":"user"},"object":"event"}"""

    private suspend fun post(
        body: String,
        headers: Map<String, String>? = null,
        on: DatabaseFbsApiFactory = factory,
    ): HttpResponse =
        on.createClient().post("/webhooks/clerk") {
            contentType(ContentType.Application.Json.withCharset(Charsets.UTF_8))
            for ((name, value) in headers ?: ClerkTestIssuer.webhookHeaders("msg_${UUID.randomUUID().toString().replace("-", "")}", body)) header(name, value)
            setBody(body)
        }

    private suspend fun account(clerkUserId: String): UserAccount = factory.db.selectOne(UserAccounts, "WHERE ClerkUserId = ?", clerkUserId)!!

    @Test
    fun `A deleted account is erased and what they made stays without them in it`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val userId = ClerkFbsApiFactory.newUserId()
        val leaver = factory.clientFor(userId, "Leaver")
        val accountId = factory.accountIdOf(leaver)
        val placeId = UUID.randomUUID()
        factory.db.insert(
            TenantMembers,
            TenantMember(
                id = placeId,
                tenantId = org.tenantId,
                userId = accountId,
                displayName = "Leaver",
                phone = "+6591234567",
                legacyChatId = "4242",
                role = MemberRole.Admin,
                notificationScope = NotificationScope.All,
                status = MemberStatus.Active,
            ),
        )
        val otherPlace = UUID.randomUUID()
        factory.db.insert(TenantMembers, TenantMember(id = otherPlace, tenantId = other.tenantId, userId = accountId, displayName = "Leaver", status = MemberStatus.Pending))
        factory.db.insert(TelegramLinks, TelegramLink(id = UUID.randomUUID(), userId = accountId, chatId = "777001", linkedAt = Instant.now()))
        factory.db.insert(
            MemberClaimTokens,
            MemberClaimToken(id = UUID.randomUUID(), userId = accountId, tenantId = org.tenantId, tokenHash = "a".repeat(64), expiresAt = Instant.now().plus(5, ChronoUnit.MINUTES)),
        )
        val facility = org.addFacility("Hall")
        val bookingId = UUID.randomUUID()
        factory.db.insert(
            Bookings,
            Booking(
                id = bookingId,
                tenantId = org.tenantId,
                facilityId = facility,
                startUtc = Instant.now().plus(1, ChronoUnit.DAYS),
                endUtc = Instant.now().plus(1, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                conduct = "Lesson",
                bookedByMemberId = placeId,
            ),
        )
        val bystander = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Bystander")
        val bystanderAccount = factory.accountIdOf(bystander)

        val response = post(deleted(userId))

        assertEquals(HttpStatusCode.OK, response.status)
        val erased = account(userId)
        assertNotNull(erased.deletedAt)
        assertNull(erased.name)
        assertNull(erased.email)
        val place = factory.db.find(TenantMembers, placeId)!!
        assertEquals("Former member", place.displayName)
        assertNull(place.phone)
        assertNull(place.legacyChatId)
        assertEquals(MemberRole.Member, place.role)
        assertEquals(NotificationScope.None, place.notificationScope)
        assertEquals(MemberStatus.Removed, place.status)
        assertEquals(MemberStatus.Removed, factory.db.find(TenantMembers, otherPlace)!!.status)
        assertFalse(factory.db.exists("SELECT 1 FROM TelegramLink WHERE UserId = ?", accountId))
        assertFalse(factory.db.exists("SELECT 1 FROM MemberClaimToken WHERE UserId = ?", accountId))
        // The booking is still theirs, as a former member
        val from = URLEncoder.encode(Instant.now().toString(), Charsets.UTF_8)
        val to = URLEncoder.encode(Instant.now().plus(3, ChronoUnit.DAYS).toString(), Charsets.UTF_8)
        val listed = org.admin.get("/t/${org.slug}/Bookings?from=$from&to=$to").json().jsonArray
        assertEquals("Former member", listed.single().jsonObject.getValue("bookedBy").jsonObject.getValue("displayName").jsonPrimitive.content)
        assertEquals(placeId, factory.db.find(Bookings, bookingId)!!.bookedByMemberId)
        // Their session is no good, and somebody else's is untouched
        assertEquals(HttpStatusCode.Unauthorized, leaver.get("/Me").status)
        assertEquals(HttpStatusCode.OK, bystander.get("/Me").status)
        assertNull(factory.db.find(UserAccounts, bystanderAccount)!!.deletedAt)
    }

    @Test
    fun `Being told twice or about somebody who never signed in or of something else changes nothing`() = runBlocking {
        val userId = ClerkFbsApiFactory.newUserId()
        val person = factory.clientFor(userId, "Person")
        factory.accountIdOf(person)
        val body = deleted(userId)
        val headers = ClerkTestIssuer.webhookHeaders("msg_same", body)

        assertEquals(HttpStatusCode.OK, post(body, headers).status)
        val erasedAt = account(userId).deletedAt
        delay(50)
        assertEquals(HttpStatusCode.OK, post(body, headers).status)
        assertEquals(erasedAt, account(userId).deletedAt)

        assertEquals(HttpStatusCode.OK, post(deleted("user_never_seen")).status)
        val other = ClerkFbsApiFactory.newUserId()
        val kept = factory.clientFor(other, "Kept")
        factory.accountIdOf(kept)
        assertEquals(HttpStatusCode.OK, post("{\"type\":\"user.updated\",\"data\":{\"id\":\"$other\"}}").status)
        assertEquals(HttpStatusCode.OK, post("this is not json at all").status)
        assertEquals(HttpStatusCode.OK, post("""{"type":"user.deleted"}""").status)
        assertNull(account(other).deletedAt)
        assertEquals(HttpStatusCode.OK, kept.get("/Me").status)
    }

    @Test
    fun `A webhook that is not signed by Clerk is refused and does nothing`() = runBlocking {
        val userId = ClerkFbsApiFactory.newUserId()
        val person = factory.clientFor(userId, "Person")
        factory.accountIdOf(person)
        val body = deleted(userId)
        val other = "whsec_" + Base64.getEncoder().encodeToString(ByteArray(32))

        val responses =
            listOf(
                post(body, emptyMap()),
                post(body, ClerkTestIssuer.webhookHeaders("msg_1", body, secret = other)),
                post(body, ClerkTestIssuer.webhookHeaders("msg_1", body, sentAt = Instant.now().minus(1, ChronoUnit.HOURS))),
                // Signed for something else
                post(body, ClerkTestIssuer.webhookHeaders("msg_1", deleted("user_other"))),
            )

        assertEquals(setOf(HttpStatusCode.Unauthorized), responses.map { it.status }.toSet())
        assertNull(account(userId).deletedAt)
        assertEquals(HttpStatusCode.OK, person.get("/Me").status)
    }

    @Test
    fun `A body that is too large is refused`() = runBlocking {
        val body = " ".repeat(300 * 1024)

        val response = post(body)

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
    }

    @Test
    fun `Without a secret set webhooks are not accepted and without Clerk there is no endpoint`() = runBlocking {
        val body = deleted("user_x")
        ClerkWithoutSecretFactory().use { noSecret ->
            assertEquals(HttpStatusCode.ServiceUnavailable, post(body, on = noSecret).status)
        }

        DatabaseFbsApiFactory().use { withoutClerk ->
            val response = withoutClerk.createClient().post("/webhooks/clerk") { setBody(body) }
            assertEquals(HttpStatusCode.NotFound, response.status)
        }
    }

    /** `ClerkFbsApiFactory` with an empty webhook secret (that class is not open for it, so the Clerk settings are the same ones here). */
    private class ClerkWithoutSecretFactory : DatabaseFbsApiFactory() {
        private val clerk = ClerkTestIssuer()

        override fun configure() {
            super.configure()
            useSetting("Clerk:Issuer", ClerkTestIssuer.ISSUER)
            useSetting("Clerk:AuthorizedParties:0", ClerkTestIssuer.APP)
            useSetting("Clerk:JwksUrl", clerk.jwksUrl)
            useSetting("Clerk:WebhookSecret", "")
        }

        override fun onClose() {
            super.onClose()
            clerk.close()
        }
    }
}
