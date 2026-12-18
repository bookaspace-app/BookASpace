package app.bookaspace.endpoints

import app.bookaspace.accounts.Account
import app.bookaspace.bookings.Booking
import app.bookaspace.members.Member
import app.bookaspace.members.MemberClaimToken
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.telegram.TelegramLink
import app.bookaspace.telegram.TelegramLinkToken
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.ClerkTestIssuer
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.json
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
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
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun deleted(clerkUserId: String) = """{"type":"user.deleted","data":{"deleted":true,"id":"$clerkUserId","object":"user"},"object":"event"}"""

    private suspend fun post(
        body: String,
        headers: Map<String, String>? = null,
        on: DatabaseApiFactory = factory,
    ): HttpResponse =
        on.createClient().post("/webhooks/clerk") {
            contentType(ContentType.Application.Json.withCharset(Charsets.UTF_8))
            for ((name, value) in headers ?: ClerkTestIssuer.webhookHeaders("msg_${UUID.randomUUID().toString().replace("-", "")}", body)) header(name, value)
            setBody(body)
        }

    private suspend fun account(clerkUserId: String): Account = factory.repos.accounts.findByClerkUserId(clerkUserId)!!

    @Test
    fun `A deleted account is erased and what they made stays without them in it`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val userId = ClerkApiFactory.newUserId()
        val leaver = factory.clientFor(userId, "Leaver")
        val accountId = factory.accountIdOf(leaver)
        val placeId = UUID.randomUUID()
        factory.repos.members.insert(
            Member(
                id = placeId,
                tenantId = org.tenantId,
                accountId = accountId,
                displayName = "Leaver",
                phone = "+6591234567",
                legacyTelegramChatId = "4242",
                role = MemberRole.Admin,
                notificationScope = NotificationScope.All,
                status = MemberStatus.Active,
            ),
        )
        val otherPlace = UUID.randomUUID()
        factory.repos.members.insert(Member(id = otherPlace, tenantId = other.tenantId, accountId = accountId, displayName = "Leaver", status = MemberStatus.Pending))
        factory.repos.telegram.save(TelegramLink(accountId = accountId, chatId = "777001"))
        factory.repos.telegram.saveToken(TelegramLinkToken(accountId = accountId, tokenHash = "b".repeat(64), expiresAt = Instant.now().plus(5, ChronoUnit.MINUTES)))
        factory.repos.members.saveClaimToken(
            MemberClaimToken(id = UUID.randomUUID(), accountId = accountId, tenantId = org.tenantId, tokenHash = "a".repeat(64), expiresAt = Instant.now().plus(5, ChronoUnit.MINUTES)),
        )
        val facility = org.addFacility("Hall")
        val bookingId = UUID.randomUUID()
        factory.repos.bookings.insert(
            Booking(
                id = bookingId,
                tenantId = org.tenantId,
                facilityId = facility,
                startsAt = Instant.now().plus(1, ChronoUnit.DAYS),
                endsAt = Instant.now().plus(1, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                title = "Lesson",
                bookedByMemberId = placeId,
            ),
        )
        val bystander = factory.clientFor(ClerkApiFactory.newUserId(), "Bystander")
        val bystanderAccount = factory.accountIdOf(bystander)

        val response = post(deleted(userId))

        assertEquals(HttpStatusCode.OK, response.status)
        val erased = account(userId)
        assertNotNull(erased.deletedAt)
        assertNull(erased.name)
        assertNull(erased.email)
        val place = factory.repos.members.find(placeId)!!
        assertEquals("Former member", place.displayName)
        assertNull(place.phone)
        assertNull(place.legacyTelegramChatId)
        assertEquals(MemberRole.Member, place.role)
        assertEquals(NotificationScope.None, place.notificationScope)
        assertEquals(MemberStatus.Removed, place.status)
        assertEquals(MemberStatus.Removed, factory.repos.members.find(otherPlace)!!.status)
        assertNull(factory.repos.telegram.findByAccount(accountId))
        assertNull(factory.repos.telegram.tokenOf(accountId))
        assertEquals(emptyList(), factory.repos.members.claimTokens(accountId, org.tenantId))
        // The booking is still theirs, as a former member
        val from = URLEncoder.encode(Instant.now().toString(), Charsets.UTF_8)
        val to = URLEncoder.encode(Instant.now().plus(3, ChronoUnit.DAYS).toString(), Charsets.UTF_8)
        val listed = org.admin.get("/t/${org.slug}/Bookings?from=$from&to=$to").json().jsonArray
        assertEquals("Former member", listed.single().jsonObject.getValue("bookedBy").jsonObject.getValue("displayName").jsonPrimitive.content)
        assertEquals(placeId, factory.repos.bookings.find(org.tenantId, bookingId)!!.bookedByMemberId)
        // Their session is no good, and somebody else's is untouched
        assertEquals(HttpStatusCode.Unauthorized, leaver.get("/Me").status)
        assertEquals(HttpStatusCode.OK, bystander.get("/Me").status)
        assertNull(factory.repos.accounts.find(bystanderAccount)!!.deletedAt)
    }

    @Test
    fun `Being told twice or about somebody who never signed in or of something else changes nothing`() = runBlocking {
        val userId = ClerkApiFactory.newUserId()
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
        val other = ClerkApiFactory.newUserId()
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
        val userId = ClerkApiFactory.newUserId()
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

        DatabaseApiFactory().use { withoutClerk ->
            val response = withoutClerk.createClient().post("/webhooks/clerk") { setBody(body) }
            assertEquals(HttpStatusCode.NotFound, response.status)
        }
    }

    /** `ClerkApiFactory` with an empty webhook secret (that class is not open for it, so the Clerk settings are the same ones here). */
    private class ClerkWithoutSecretFactory : DatabaseApiFactory() {
        private val clerk = ClerkTestIssuer()

        override fun configure() {
            super.configure()
            useSetting("bookaspace.clerk.issuer", ClerkTestIssuer.ISSUER)
            useSetting("bookaspace.clerk.authorizedParties", ClerkTestIssuer.APP)
            useSetting("bookaspace.clerk.jwksUrl", clerk.jwksUrl)
            useSetting("bookaspace.clerk.webhookSecret", "")
        }

        override fun onClose() {
            super.onClose()
            clerk.close()
        }
    }
}
