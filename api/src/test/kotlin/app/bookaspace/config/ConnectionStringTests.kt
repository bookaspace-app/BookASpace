package app.bookaspace.config

import app.bookaspace.config.ConnectionString.SslMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionStringTests {
    @Test
    fun `The string in the README is read`() {
        val cs = ConnectionString.parse("Server=gateway01.tidbcloud.com;Port=4000;User ID=me.root;Password=pass;Database=bookaspace;SslMode=VerifyFull")

        assertEquals("gateway01.tidbcloud.com", cs.server)
        assertEquals(4000, cs.port)
        assertEquals("me.root", cs.user)
        assertEquals("pass", cs.password)
        assertEquals("bookaspace", cs.database)
        assertEquals(SslMode.VerifyFull, cs.sslMode)
        assertTrue(cs.jdbcUrl.startsWith("jdbc:mysql://gateway01.tidbcloud.com:4000/bookaspace?"))
        assertTrue("sslMode=VERIFY_IDENTITY" in cs.jdbcUrl)
    }

    @Test
    fun `The names MySqlConnector knows are accepted, without regard to case or spaces`() {
        for (user in listOf("User ID", "UserID", "uid", "User", "Username", "user id")) {
            assertEquals("u", ConnectionString.parse("Server=h;$user=u").user, user)
        }
        for (password in listOf("Password", "Pwd", "PASSWORD")) {
            assertEquals("pw", ConnectionString.parse("Server=h;$password=pw").password, password)
        }
        for (server in listOf("Server", "Host", "Data Source", "DataSource", "Address", "Addr", "Network Address")) {
            assertEquals("h", ConnectionString.parse("$server=h").server, server)
        }
        assertEquals("d", ConnectionString.parse("Server=h;Initial Catalog=d").database)
        assertEquals("d", ConnectionString.parse("Server=h;DATABASE=d").database)
    }

    @Test
    fun `Every SslMode becomes the one of Connector J`() {
        val expected = mapOf("None" to "DISABLED", "Preferred" to "PREFERRED", "Required" to "REQUIRED", "VerifyCA" to "VERIFY_CA", "VerifyFull" to "VERIFY_IDENTITY")
        for ((ado, jdbc) in expected) {
            assertTrue("sslMode=$jdbc&" in ConnectionString.parse("Server=h;SslMode=$ado").jdbcUrl, ado)
            assertTrue("sslMode=$jdbc&" in ConnectionString.parse("Server=h;Ssl Mode=${ado.lowercase()}").jdbcUrl, ado)
        }
        assertEquals(SslMode.Preferred, ConnectionString.parse("Server=h").sslMode)
        assertFailsWith<IllegalArgumentException> { ConnectionString.parse("Server=h;SslMode=Sometimes") }
    }

    @Test
    fun `The port is 3306 unless it is given`() {
        assertEquals(3306, ConnectionString.parse("Server=h").port)
        assertTrue(ConnectionString.parse("Server=h").jdbcUrl.startsWith("jdbc:mysql://h:3306/?"))
        assertFailsWith<IllegalArgumentException> { ConnectionString.parse("Server=h;Port=x") }
    }

    @Test
    fun `The same connection to another database, or to none`() {
        val cs = ConnectionString.parse("Server=127.0.0.1;Port=4000;User ID=root;Database=bookaspace")

        assertEquals("bookaspace_test", cs.withDatabase("bookaspace_test").database)
        assertNull(cs.withDatabase(null).database)
        assertNull(cs.withDatabase("").database)
        assertTrue(cs.withDatabase(null).jdbcUrl.startsWith("jdbc:mysql://127.0.0.1:4000/?"))
        assertEquals("bookaspace", cs.database)
        assertEquals("root", cs.withDatabase("x").user)
        assertNull(ConnectionString.parse("Server=h;Database=").database)
    }

    @Test
    fun `Values in quotes can have a semicolon and an equals sign in them`() {
        val cs = ConnectionString.parse("""Server=h;Password="a;b=c";User ID='it''s'; Database = bookaspace ;""")

        assertEquals("a;b=c", cs.password)
        assertEquals("it's", cs.user)
        assertEquals("bookaspace", cs.database)
        assertEquals(cs, ConnectionString.parse(cs.toAdoNetString()))
    }

    @Test
    fun `The database name is made safe for the URL and hosts that are IPv6 or many are written as Connector J has them`() {
        assertTrue("/a%20b%2Fc?" in ConnectionString.parse("Server=h;Database=a b/c").jdbcUrl)
        assertTrue("//[::1]:4000/" in ConnectionString.parse("Server=::1;Port=4000").jdbcUrl)
        assertTrue("//a:4000,b:4000/" in ConnectionString.parse("Server=a,b;Port=4000").jdbcUrl)
    }

    @Test
    fun `The pool size and timeout are taken, and unknown keys are kept and not used`() {
        val cs = ConnectionString.parse("Server=h;Maximum Pool Size=7;Connection Timeout=3;Default Command Timeout=60")

        assertEquals(7, cs.maxPoolSize)
        assertEquals(3, cs.connectionTimeoutSeconds)
        assertEquals(mapOf("Default Command Timeout" to "60"), cs.others)
        assertEquals(cs, ConnectionString.parse(cs.toAdoNetString()))
    }

    @Test
    fun `The URL pins times to UTC, whatever the time zone of the JVM`() {
        val url = ConnectionString.parse("Server=h").jdbcUrl

        assertTrue("connectionTimeZone=UTC" in url)
        assertTrue("forceConnectionTimeZoneToSession=true" in url)
    }

    @Test
    fun `A string with no server, or with something that is not a pair, is refused`() {
        assertFailsWith<IllegalArgumentException> { ConnectionString.parse("Port=4000") }
        assertFailsWith<IllegalArgumentException> { ConnectionString.parse("") }
        assertFailsWith<IllegalArgumentException> { ConnectionString.parse("Server=h;oops") }
        assertFailsWith<IllegalArgumentException> { ConnectionString.parse("Server=h;=x") }
        assertFailsWith<IllegalArgumentException> { ConnectionString.parse("Server=h;Password=\"open") }
    }

    @Test
    fun `The password is not shown`() {
        val cs = ConnectionString.parse("Server=h;User ID=u;Password=hunter2")

        assertFalse("hunter2" in cs.toString())
        assertTrue("hunter2" in cs.toAdoNetString())
    }
}
