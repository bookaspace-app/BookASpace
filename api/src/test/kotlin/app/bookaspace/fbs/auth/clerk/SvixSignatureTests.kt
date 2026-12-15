package app.bookaspace.fbs.auth.clerk

import app.bookaspace.fbs.testing.ClerkTestIssuer
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Whether a webhook is from Clerk: signed over what was sent, with the secret, and recently. */
class SvixSignatureTests {
    private val now: Instant = Instant.parse("2026-10-05T09:00:00Z")
    private val body = """{"type":"user.deleted","data":{"id":"user_1","deleted":true}}"""

    private fun valid(headers: Map<String, String>, body: String = this.body, secret: String? = null, at: Instant? = null) =
        SvixSignature.isValid(secret ?: ClerkTestIssuer.WEBHOOK_SECRET, headers["svix-id"], headers["svix-timestamp"], headers["svix-signature"], body, at ?: now)

    private fun minutes(m: Double): Instant = now.plusMillis((m * 60_000).toLong())

    @Test
    fun `What is signed with the secret over what was sent is valid`() {
        assertTrue(valid(ClerkTestIssuer.webhookHeaders("msg_1", body, now)))
    }

    @Test
    fun `Any of several signatures will do as there are two while a secret is being changed`() {
        val headers = ClerkTestIssuer.webhookHeaders("msg_1", body, now).toMutableMap()
        headers["svix-signature"] = "v1,AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA= " + headers.getValue("svix-signature")

        assertTrue(valid(headers))
    }

    @Test
    fun `A change to the body the id or the time is not valid`() {
        val headers = ClerkTestIssuer.webhookHeaders("msg_1", body, now)

        assertFalse(valid(headers, body.replace("user_1", "user_2")))
        assertFalse(valid(headers + ("svix-id" to "msg_2")))
        assertFalse(valid(headers + ("svix-timestamp" to (now.epochSecond + 1).toString())))
    }

    @Test
    fun `Another secret is not valid`() {
        val other = "whsec_" + Base64.getEncoder().encodeToString(ByteArray(32))

        assertFalse(valid(ClerkTestIssuer.webhookHeaders("msg_1", body, now, secret = other)))
        assertFalse(valid(ClerkTestIssuer.webhookHeaders("msg_1", body, now), secret = other))
    }

    @Test
    fun `One that is too old or from too far ahead is not valid and five minutes either way is`() {
        assertTrue(valid(ClerkTestIssuer.webhookHeaders("msg_1", body, minutes(-4.9))))
        assertTrue(valid(ClerkTestIssuer.webhookHeaders("msg_1", body, minutes(4.9))))
        assertFalse(valid(ClerkTestIssuer.webhookHeaders("msg_1", body, minutes(-5.1))))
        assertFalse(valid(ClerkTestIssuer.webhookHeaders("msg_1", body, minutes(5.1))))
    }

    @Test
    fun `Missing or malformed headers and secrets are not valid and do not throw`() {
        val good = ClerkTestIssuer.webhookHeaders("msg_1", body, now)

        assertFalse(valid(emptyMap()))
        assertFalse(valid(good + ("svix-timestamp" to "yesterday")))
        assertFalse(valid(good + ("svix-signature" to "v2," + good.getValue("svix-signature").substring(3))))
        assertFalse(valid(good + ("svix-signature" to "v1,not base64!")))
        assertFalse(valid(good + ("svix-signature" to "")))
        assertFalse(valid(good, secret = "whsec_not base64!"))
    }
}
