package app.bookaspace.platform

import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.TestDatabase
import app.bookaspace.testing.assertStatus
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/**
 * The hosting platform calls /health from inside the container to know when a new version is
 * ready, so it has to answer without signing in.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HealthTests {
    private val factory = DatabaseApiFactory()

    @AfterAll
    fun close() = factory.close()

    @Test
    fun `Health is healthy without signing in`() = runBlocking {
        val client = factory.createClient()

        val response = client.get("/health")

        response.assertStatus(HttpStatusCode.OK)
        // Only the status, nothing about what was checked
        assertEquals("Healthy", response.bodyAsText())
    }
}

/** A new version that can't reach the database isn't ready to take over from the one that is running. */
class DatabaseHealthTests {
    private class FactoryWithDatabase(private val url: String, private val user: String? = null, private val password: String? = null) : DatabaseApiFactory() {
        override fun configure() {
            super.configure()
            useSetting("bookaspace.database.url", url)
            user?.let { useSetting("bookaspace.database.user", it) }
            password?.let { useSetting("bookaspace.database.password", it) }
            useSetting("bookaspace.database.connectionTimeout", "PT2S")
            // What is being tested is that it can be reached, not that its schema is there
            useSetting("bookaspace.validateDatabaseSchema", "false")
        }
    }

    @Test
    fun `It is healthy when the database answers`() = runBlocking {
        val database = TestDatabase.shared()
        FactoryWithDatabase(database.settings.url, database.settings.user, database.settings.password).use { factory ->
            val client = factory.createClient()

            val response = client.get("/health")

            response.assertStatus(HttpStatusCode.OK)
            assertEquals("Healthy", response.bodyAsText())
        }
    }

    @Test
    fun `It is unhealthy when the database does not answer and says nothing more`() = runBlocking {
        // Nothing is listening there
        FactoryWithDatabase("jdbc:mysql://127.0.0.1:1/bookaspace", "root").use { factory ->
            val client = factory.createClient()

            val response = client.get("/health")

            response.assertStatus(HttpStatusCode.ServiceUnavailable)
            assertEquals("Unhealthy", response.bodyAsText())
        }
    }
}
