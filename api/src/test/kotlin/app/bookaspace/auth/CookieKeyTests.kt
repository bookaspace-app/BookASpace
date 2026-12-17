package app.bookaspace.auth

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The key cookies are encrypted with. */
class CookieKeyTests {
    @Test
    fun `A persisted key is made once and read from then on`() {
        val directory = Files.createTempDirectory("bookaspace-keys")
        try {
            val first = CookieKey.persisted(directory.resolve("nested").toString())
            val second = CookieKey.persisted(directory.resolve("nested").toString())
            assertEquals(32, first.bytes.size)
            assertContentEquals(first.bytes, second.bytes)
            // Only the key is left, not what it was made through
            assertEquals(listOf("bookaspace-cookie-key.txt"), Files.list(directory.resolve("nested")).use { s -> s.map { it.fileName.toString() }.toList() })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun `An ephemeral key is another one each time`() {
        assertFalse(CookieKey.ephemeral().bytes.contentEquals(CookieKey.ephemeral().bytes))
    }

    @Test
    fun `Dates in cookies are in HTTP format`() {
        assertTrue(CookieAuthentication.httpDate(java.time.Instant.EPOCH) == "Thu, 01 Jan 1970 00:00:00 GMT")
    }
}
