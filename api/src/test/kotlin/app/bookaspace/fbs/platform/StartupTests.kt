package app.bookaspace.fbs.platform

import app.bookaspace.fbs.testing.FbsApiFactory
import app.bookaspace.fbs.testing.TestDatabase
import app.bookaspace.fbs.testing.assertStatus
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A version whose schema hasn't been applied yet has to fail to start, so a deploy that is waiting on
 * its health check never takes traffic.
 */
class StartupTests {
    private class FbsApiFactoryWithDatabase(private val connectionString: String, private val validate: Boolean?) : FbsApiFactory() {
        override fun configure() {
            super.configure()
            useSetting("ConnectionStrings:db", connectionString)
            if (validate != null) useSetting("Startup:ValidateDatabaseSchema", validate.toString())
        }
    }

    private fun factory(connectionString: String, validate: Boolean? = null) = FbsApiFactoryWithDatabase(connectionString, validate)

    @Test
    fun `The api does not start without a database`() = runBlocking {
        FbsApiFactory().use { factory ->
            val exception = assertFailsWith<IllegalStateException> { factory.createClient() }

            assertTrue(exception.message!!.contains("ConnectionStrings:db"), exception.message)
        }
    }

    @Test
    fun `The api does not start against a database that is missing the schema`() = runBlocking {
        TestDatabase.create().use { database ->
            factory(database.connectionString.toAdoNetString()).use { factory ->
                val exception = assertFailsWith<IllegalStateException> { factory.createClient() }

                assertTrue(exception.message!!.contains("migrator"), exception.message)
                assertTrue(exception.message!!.contains("Migrations not run: 1"), exception.message)
            }
        }
    }

    @Test
    fun `The api does not start against a database whose tables are not what this version describes`() = runBlocking {
        TestDatabase.create(withSchema = true).use { database ->
            database.connect().use { db -> db.transaction { exec("ALTER TABLE bookings DROP COLUMN title") } }
            factory(database.connectionString.toAdoNetString()).use { factory ->
                val exception = assertFailsWith<IllegalStateException> { factory.createClient() }

                assertTrue(exception.message!!.contains("Schema differs"), exception.message)
            }
        }
    }

    @Test
    fun `The api starts once the schema has been applied`() = runBlocking {
        TestDatabase.create(withSchema = true).use { database ->
            factory(database.connectionString.toAdoNetString()).use { factory ->
                val client = factory.createClient()

                client.get("/health").assertStatus(HttpStatusCode.OK)
            }
        }
    }

    @Test
    fun `The check can be turned off`() = runBlocking {
        TestDatabase.create().use { database ->
            factory(database.connectionString.toAdoNetString(), validate = false).use { factory ->
                val client = factory.createClient()

                client.get("/health").assertStatus(HttpStatusCode.OK)
            }
        }
    }
}
