package app.bookaspace.legacy

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoginCodeTests {
    private val sent = Instant.parse("2030-01-01T10:00:00Z")

    @Test
    fun `A code is kept as the hash Node's scryptSync makes of it, salted with the phone number`() {
        // scryptSync('123456', '6591234567', 64) in Node, whose defaults are N=16384, r=8, p=1
        val stored = LoginCode("+6591234567", "E29BDA64769B6AE865190FDD3D381E1E7AF657A66681C784D1607B2E282B6AA0E1CA4AA2413DB32F17E103976B00CC2909F555493D9E29E83D4FAD9CEEABC864", sent)

        assertTrue(stored.matches("123456"))
        assertFalse(stored.matches("654321"))
        assertEquals(stored.codeHash, LoginCode.issue("123456", "+6591234567", sent).codeHash)
    }

    @Test
    fun `A code expires after five minutes and can be replaced after a minute`() {
        val code = LoginCode.issue("123456", "+6591234567", sent)

        assertFalse(code.isExpired(sent.plusSeconds(299)))
        assertTrue(code.isExpired(sent.plusSeconds(301)))
        assertFalse(code.canBeReplaced(sent.plusSeconds(59)))
        assertTrue(code.canBeReplaced(sent.plusSeconds(60)))
    }
}
