package app.bookaspace.platform

import app.bookaspace.config.DatabaseSettings
import app.bookaspace.testing.ApiFactory
import app.bookaspace.testing.TestDatabase
import app.bookaspace.testing.assertStatus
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
    private class ApiFactoryWithDatabase(private val database: DatabaseSettings, private val validate: Boolean?) : ApiFactory() {
        override fun configure() {
            super.configure()
            useSetting("bookaspace.database.url", database.url)
            database.user?.let { useSetting("bookaspace.database.user", it) }
            database.password?.let { useSetting("bookaspace.database.password", it) }
            if (validate != null) useSetting("bookaspace.validateDatabaseSchema", validate.toString())
        }
    }

    private fun factory(database: DatabaseSettings, validate: Boolean? = null) = ApiFactoryWithDatabase(database, validate)

    @Test
    fun `The api does not start without a database`() = runBlocking {
        ApiFactory().use { factory ->
            val exception = assertFailsWith<Exception> { factory.createClient() }

            assertTrue(exception.message!!.contains("database"), exception.message)
        }
    }

    @Test
    fun `The api does not start against a database that is missing the schema`() = runBlocking {
        TestDatabase.create().use { database ->
            factory(database.settings).use { factory ->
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
            factory(database.settings).use { factory ->
                val exception = assertFailsWith<IllegalStateException> { factory.createClient() }

                assertTrue(exception.message!!.contains("Schema differs"), exception.message)
            }
        }
    }

    @Test
    fun `The api starts once the schema has been applied`() = runBlocking {
        TestDatabase.create(withSchema = true).use { database ->
            factory(database.settings).use { factory ->
                val client = factory.createClient()

                client.get("/health").assertStatus(HttpStatusCode.OK)
            }
        }
    }

    @Test
    fun `The check can be turned off`() = runBlocking {
        TestDatabase.create().use { database ->
            factory(database.settings, validate = false).use { factory ->
                val client = factory.createClient()

                client.get("/health").assertStatus(HttpStatusCode.OK)
            }
        }
    }
}
