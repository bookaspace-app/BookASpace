package app.bookaspace.config

import java.nio.file.Files
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigurationTests {
    private fun load(env: Map<String, String> = emptyMap(), overrides: Map<String, String?> = emptyMap(), environmentName: String? = null) =
        Configuration.load(environment = env, overrides = overrides, environmentName = environmentName)

    @Test
    fun `The environment is Production unless ASPNETCORE_ENVIRONMENT says otherwise`() {
        assertEquals("Production", load().environmentName)
        assertTrue(load().isProduction)
        assertEquals("Development", load(mapOf("ASPNETCORE_ENVIRONMENT" to "Development")).environmentName)
        assertTrue(load(mapOf("ASPNETCORE_ENVIRONMENT" to "development")).isDevelopment)
        assertEquals("Staging", load(mapOf("ASPNETCORE_ENVIRONMENT" to "Development", "DOTNET_ENVIRONMENT" to "x"), environmentName = "Staging").environmentName)
        assertEquals("Production", load(mapOf("ASPNETCORE_ENVIRONMENT" to " ")).environmentName)
    }

    @Test
    fun `The defaults are those of appsettings json, and keys are not case sensitive`() {
        val config = load()

        assertEquals("Information", config["Logging:LogLevel:Default"])
        assertEquals("Warning", config["logging:loglevel:microsoft.aspnetcore"])
        assertEquals("*", config["AllowedHosts"])
        assertNull(config["Nothing:Here"])
    }

    @Test
    fun `The settings of the environment are read as well, from the file for it`() {
        val loaded = Configuration.load(environment = emptyMap(), environmentName = "Development", classLoader = classLoaderWith("appsettings.Development.json" to """{"Logging": {"LogLevel": {"Default": "Debug"}}}"""))

        assertEquals("Debug", loaded["Logging:LogLevel:Default"])
    }

    @Test
    fun `Environment variables take the place of the defaults, with a double underscore for the colon`() {
        val config = load(mapOf("Logging__LogLevel__Default" to "Trace", "ConnectionStrings__db" to "Server=x", "NOT_A_SETTING" to "1", "Clerk__AuthorizedParties__0" to "a", "Clerk__AuthorizedParties__1" to "b"))

        assertEquals("Trace", config["Logging:LogLevel:Default"])
        assertEquals("Warning", config["Logging:LogLevel:Microsoft.AspNetCore"])
        assertEquals("Server=x", config["ConnectionStrings:db"])
        assertEquals("Server=x", config["connectionstrings:DB"])
        assertEquals("1", config["NOT_A_SETTING"])
        assertEquals(listOf("a", "b"), config.getArray("Clerk:AuthorizedParties"))
    }

    @Test
    fun `The overrides win over everything else, which is what tests use in place of UseSetting`() {
        val config = load(mapOf("Limits__MaxUnits" to "5"), overrides = mapOf("limits:maxunits" to "1", "RateLimits:Limits:create-organization:PermitLimit" to "1"))

        assertEquals(1, config.getInt("Limits:MaxUnits"))
        assertEquals(1, config.getInt("RateLimits:Limits:create-organization:PermitLimit"))
        assertEquals(1, config.section("Limits").getInt("MaxUnits"))
    }

    @Test
    fun `Arrays come in the order of their indexes, from any source`() {
        val config =
            Configuration.load(
                environment = mapOf("Clerk__AuthorizedParties__2" to "env"),
                environmentName = "Production",
                classLoader = classLoaderWith("appsettings.json" to """{"Clerk": {"AuthorizedParties": ["json0", "json1"]}, "N": {"a": [10, 9, 8]}}"""),
            )

        assertEquals(listOf("json0", "json1", "env"), config.getArray("Clerk:AuthorizedParties"))
        assertEquals(listOf("10", "9", "8"), config.getArray("N:a"))
        assertEquals(emptyList(), config.getArray("Not:There"))
        assertEquals("json1", config["Clerk:AuthorizedParties:1"])
    }

    @Test
    fun `A later source replaces an array item and a null in a file is no value`() {
        val config =
            Configuration.load(
                environment = mapOf("A__B__1" to "x"),
                environmentName = "Production",
                classLoader = classLoaderWith("appsettings.json" to """{"A": {"B": ["0", "1", "2"], "Nothing": null}}"""),
            )

        assertEquals(listOf("0", "x", "2"), config.getArray("A:B"))
        assertNull(config["A:Nothing"])
        assertTrue(config.exists("A:Nothing"))
    }

    @Test
    fun `Typed getters read the values the way dotnet does`() {
        val config =
            Configuration.of(
                "I" to "42",
                "Neg" to "-7",
                "L" to "9000000000",
                "D" to "1.5",
                "T1" to "True",
                "T2" to "false",
                "T3" to " TRUE ",
                "S" to "",
            )

        assertEquals(42, config.getInt("I"))
        assertEquals(-7, config.getInt("Neg"))
        assertEquals(9_000_000_000L, config.getLong("L"))
        assertEquals(1.5, config.getDouble("D"))
        assertEquals(true, config.getBoolean("T1"))
        assertEquals(false, config.getBoolean("T2"))
        assertEquals(true, config.getBoolean("T3"))
        assertEquals("", config["S"])
        assertNull(config.getInt("Missing"))
        assertEquals(5, config.getInt("Missing", 5))
        assertEquals(true, config.getBoolean("Missing", true))
        assertEquals("x", config.getString("Missing", "x"))
    }

    @Test
    fun `A value that is not of the type is an error that says which key`() {
        val config = Configuration.of("I" to "forty", "B" to "yes", "T" to "soon", "Limits:Max" to "x")

        assertTrue(assertFailsWith<IllegalStateException> { config.getInt("I") }.message!!.contains("I"))
        assertFailsWith<IllegalStateException> { config.getBoolean("B") }
        assertFailsWith<IllegalStateException> { config.getDuration("T") }
        assertTrue(assertFailsWith<IllegalStateException> { config.section("Limits").getInt("Max") }.message!!.contains("Limits:Max"))
        assertTrue(assertFailsWith<IllegalStateException> { config.require("Nothing") }.message!!.contains("Nothing is required"))
    }

    @Test
    fun `Durations are read in the format of a time span`() {
        val config =
            Configuration.of(
                "A" to "00:00:01",
                "B" to "00:05:00",
                "C" to "1.12:00:00",
                "D" to "00:00:00.250",
                "E" to "7",
                "F" to "-00:00:30",
                "G" to "02:30",
                "H" to "10.00:00",
                "I" to "00:00:00.1234567",
            )

        assertEquals(Duration.ofSeconds(1), config.getDuration("A"))
        assertEquals(Duration.ofMinutes(5), config.getDuration("B"))
        assertEquals(Duration.ofHours(36), config.getDuration("C"))
        assertEquals(Duration.ofMillis(250), config.getDuration("D"))
        assertEquals(Duration.ofDays(7), config.getDuration("E"))
        assertEquals(Duration.ofSeconds(-30), config.getDuration("F"))
        assertEquals(Duration.ofMinutes(150), config.getDuration("G"))
        assertEquals(Duration.ofDays(10), config.getDuration("H"))
        assertEquals(Duration.ofNanos(123_456_700), config.getDuration("I"))
        assertEquals(Duration.ofSeconds(9), config.getDuration("Nope", Duration.ofSeconds(9)))
    }

    @Test
    fun `Durations that are not time spans are refused`() {
        for (bad in listOf("", "1s", "24:00:00", "00:60:00", "00:00:60", "1:2:3:4", "00:00:00.12345678", "abc", "00:00:")) {
            assertFailsWith<IllegalStateException>("'$bad'") { Configuration.of("T" to bad).getDuration("T") }
        }
    }

    @Test
    fun `Enums are read by name in any case`() {
        val config = Configuration.of("E" to "deleted", "Bad" to "nope")

        assertEquals(Thread.State.NEW, Configuration.of("E" to "new").getEnum<Thread.State>("E"))
        assertNull(config.getEnum<Thread.State>("Missing"))
        assertFailsWith<IllegalStateException> { config.getEnum<Thread.State>("Bad") }
    }

    @Test
    fun `A section is a view of the keys below it`() {
        val config = Configuration.of("Telegram:Token" to "t", "Telegram:Webhook:Secret" to "s", "Telegramx:Y" to "no", "Other" to "o")
        val telegram = config.section("Telegram")

        assertEquals("t", telegram["Token"])
        assertEquals("s", telegram["webhook:secret"])
        assertEquals("s", telegram.section("Webhook")["Secret"])
        assertEquals(listOf("Token", "Webhook"), telegram.children())
        assertEquals(listOf("Other", "Telegram", "Telegramx"), config.children())
        assertTrue(config.exists("Telegram"))
        assertTrue(config.exists("Telegram:Webhook"))
        assertFalse(config.exists("Tele"))
        assertFalse(telegram.exists("Nothing"))
    }

    @Test
    fun `Files in a content root add to the ones on the class path`() {
        val directory = Files.createTempDirectory("bookaspace-config")
        try {
            Files.writeString(directory.resolve("appsettings.json"), """{"AllowedHosts": "example.com"}""")
            Files.writeString(directory.resolve("appsettings.Production.json"), """{"Extra": {"Setting": 3}}""")

            val config = Configuration.load(environment = emptyMap(), contentRoot = directory)

            assertEquals("example.com", config["AllowedHosts"])
            assertEquals(3, config.getInt("Extra:Setting"))
            assertEquals("Information", config["Logging:LogLevel:Default"])
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun `Showing a configuration does not show its values, which can be secrets`() {
        val shown = Configuration.of("Telegram:Token" to "123:secret-value").toString()

        assertFalse(shown.contains("secret-value"))
        assertTrue(shown.contains("Telegram:Token"))
    }

    private fun classLoaderWith(vararg files: Pair<String, String>): ClassLoader {
        val contents = files.toMap()
        return object : ClassLoader(null) {
            override fun getResourceAsStream(name: String) = contents[name]?.byteInputStream()
        }
    }
}
