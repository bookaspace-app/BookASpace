package app.bookaspace.config

import io.ktor.server.config.ApplicationConfig
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.config.mergeWith
import java.time.Duration
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppSettingsTests {
    private val required =
        arrayOf(
            "bookaspace.database.url" to "jdbc:mysql://127.0.0.1:4000/bookaspace",
            "bookaspace.telegram.token" to "1:t",
            "bookaspace.telegram.webhookUrl" to "https://example.test/bot",
            "bookaspace.telegram.webhookSecret" to "0123456789abcdef",
            "bookaspace.google.serviceAccountJsonBase64" to "e30=",
        )

    private fun settings(vararg values: Pair<String, String>) = AppSettings.from(MapApplicationConfig(*required, *values))

    @Test
    fun `application yaml has the defaults, and every key in it is one the settings read`() {
        val file = ApplicationConfig("application.yaml").mergeWith(MapApplicationConfig(*required))
        val read = AppSettings.from(file)

        assertEquals("0.0.0.0", file.property("ktor.deployment.host").getString())
        assertEquals("8080", file.property("ktor.deployment.port").getString())
        assertEquals("jdbc:mysql://127.0.0.1:4000/bookaspace", read.database.url)
        assertEquals(20, read.database.maxPoolSize)
        assertEquals(8, read.outbox.maxAttempts)
        assertEquals(false, read.clerk.enabled)
        assertTrue(read.rateLimits)
    }

    @Test
    fun `A setting of the yaml file that is not set is left out, so that what is missing is what is said to be`() {
        // Only what is in the yaml file, as the application reads it: the variables of the test run are not set
        val failure = assertFailsWith<IllegalStateException> { AppSettings.from(ApplicationConfig("application.yaml")) }

        assertTrue(failure.message!!.startsWith("A setting is missing or wrong"), failure.message)
        assertTrue(!failure.message!!.contains("maxPoolSize"), failure.message)

        // With the database address only, what is said to be missing is the next one that is needed and not a setting that has a default
        val partial = assertFailsWith<IllegalStateException> { AppSettings.from(ApplicationConfig("application.yaml").mergeWith(MapApplicationConfig("bookaspace.database.url" to "jdbc:mysql://db/app"))) }
        assertTrue(!partial.message!!.contains("maxPoolSize"), partial.message)
    }

    @Test
    fun `settings are typed, and durations are ISO 8601`() {
        val id = UUID.randomUUID()
        val read =
            settings(
                "bookaspace.database.url" to "jdbc:mysql://db:4000/app",
                "bookaspace.database.connectionTimeout" to "PT2S",
                "bookaspace.limits.maxTeams" to "7",
                "bookaspace.outbox.pollInterval" to "PT1S",
                "bookaspace.outbox.tenantId" to id.toString(),
                "bookaspace.clerk.issuer" to "https://clerk.example.test",
                "bookaspace.clerk.authorizedParties" to "https://a.test, https://b.test",
                "bookaspace.rateLimits" to "false",
            )

        assertEquals(Duration.ofSeconds(2), read.database.connectionTimeout)
        assertEquals(7, read.limits.maxTeams)
        assertEquals(Duration.ofSeconds(1), read.outbox.pollInterval)
        assertEquals(id, read.outbox.tenantId)
        assertEquals(listOf("https://a.test", "https://b.test"), read.clerk.authorizedPartyList)
        assertTrue(read.clerk.enabled)
        assertEquals(false, read.rateLimits)
    }

    @Test
    fun `The address of MCP is the API's and mcp, over https, and needs Clerk`() {
        val clerk = arrayOf("bookaspace.clerk.issuer" to "https://clerk.example.test", "bookaspace.clerk.authorizedParties" to "https://a.test")
        fun mcp(url: String) = settings(*clerk, "bookaspace.mcp.resourceUrl" to url).mcp

        val read = mcp("https://api.example.test/mcp")
        assertTrue(read.enabled)
        assertEquals("api.example.test", read.host)
        assertEquals("https://api.example.test/.well-known/oauth-protected-resource/mcp", read.metadataUrl)
        assertTrue(mcp("http://localhost:5204/mcp").enabled)
        assertEquals(false, settings(*clerk).mcp.enabled)

        for (wrong in listOf("http://api.example.test/mcp", "https://api.example.test", "https://api.example.test/mcp/", "https://api.example.test/mcp?a=b", "api.example.test/mcp")) {
            val failure = assertFailsWith<Exception>(wrong) { mcp(wrong) }
            assertTrue(failure.toString().contains("MCP_RESOURCE_URL"), failure.toString())
        }
        val withoutClerk = assertFailsWith<Exception> { settings("bookaspace.mcp.resourceUrl" to "https://api.example.test/mcp") }
        assertTrue(withoutClerk.toString().contains("CLERK_ISSUER"), withoutClerk.toString())
    }

    @Test
    fun `a setting that is not there has its default`() {
        val read = settings("bookaspace.database.url" to "jdbc:mysql://db:4000/app")

        assertEquals(Duration.ofSeconds(10), read.outbox.pollInterval)
        assertNull(read.outbox.tenantId)
        assertEquals(true, read.cookie.secure)
        assertEquals(25, read.telegram.messagesPerSecond)
        assertEquals(listOf("https://bookaspace.app", "https://*.bookaspace.pages.dev"), read.corsOriginList)
        assertNull(read.phoneTenantSlug)
    }

    @Test
    fun `what is missing or wrong stops the start`() {
        assertFailsWith<Exception> { AppSettings.from(MapApplicationConfig("bookaspace.database.url" to "jdbc:mysql://db/app")) }
        assertFailsWith<Exception> { AppSettings.from(MapApplicationConfig(*required.filter { it.first != "bookaspace.telegram.token" }.toTypedArray())) }
        assertFailsWith<Exception> { AppSettings.from(MapApplicationConfig()) }
        assertFailsWith<Exception> { settings("bookaspace.database.url" to "mysql://db/app") }
        assertFailsWith<Exception> { settings("bookaspace.database.url" to "jdbc:mysql://db/app", "bookaspace.telegram.webhookSecret" to "short") }
        assertFailsWith<Exception> { settings("bookaspace.database.url" to "jdbc:mysql://db/app", "bookaspace.clerk.issuer" to "https://c.test") }
        assertFailsWith<Exception> { settings("bookaspace.database.url" to "jdbc:mysql://db/app", "bookaspace.outbox.pollInterval" to "soon") }
    }

    @Test
    fun `a database URL says which database it is, and can be pointed at another`() {
        val database = DatabaseSettings("jdbc:mysql://a:4000,b:4000/bookaspace?user=me&password=pw")

        assertEquals("bookaspace", database.name)
        assertEquals("jdbc:mysql://a:4000,b:4000?user=me&password=pw", database.inDatabase(null).url)
        assertEquals("jdbc:mysql://a:4000,b:4000/other?user=me&password=pw", database.inDatabase("other").url)
        assertNull(DatabaseSettings("jdbc:mysql://127.0.0.1:4000").name)
        assertEquals("jdbc:mysql://127.0.0.1:4000/x", DatabaseSettings("jdbc:mysql://127.0.0.1:4000").inDatabase("x").url)
        assertTrue("pw" !in DatabaseSettings("jdbc:mysql://me:pw@a:4000/bookaspace").toString())
        assertTrue("pw" !in database.toString())
    }
}
