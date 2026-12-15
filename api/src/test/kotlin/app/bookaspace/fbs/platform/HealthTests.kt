package app.bookaspace.fbs.platform

import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.ProductionFbsApiFactory
import app.bookaspace.fbs.testing.TestDatabase
import app.bookaspace.fbs.testing.assertStatus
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
 * ready, so it has to answer in production, and without signing in.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HealthTests {
    private val factory = ProductionFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    @Test
    fun `Health is healthy in production without signing in`() = runBlocking {
        val client = factory.createClient()

        val response = client.get("/health")

        response.assertStatus(HttpStatusCode.OK)
        // Only the status, nothing about what was checked
        assertEquals("Healthy", response.bodyAsText())
    }

    @Test
    fun `Only health is exposed in production`() = runBlocking {
        val client = factory.createClient()

        val response = client.get("/alive")

        response.assertStatus(HttpStatusCode.NotFound)
    }
}

/** A new version that can't reach the database isn't ready to take over from the one that is running. */
class DatabaseHealthTests {
    private class FactoryWithConnectionString(private val connectionString: String) : DatabaseFbsApiFactory() {
        override val environmentName: String get() = "Production"

        override fun configure() {
            super.configure()
            useSetting("ConnectionStrings:db", connectionString)
            // What is being tested is that it can be reached, not that its schema is there
            useSetting("Startup:ValidateDatabaseSchema", "false")
        }
    }

    @Test
    fun `It is healthy when the database answers`() = runBlocking {
        val database = TestDatabase.shared()
        FactoryWithConnectionString(database.connectionString.toAdoNetString()).use { factory ->
            val client = factory.createClient()

            val response = client.get("/health")

            response.assertStatus(HttpStatusCode.OK)
            assertEquals("Healthy", response.bodyAsText())
        }
    }

    @Test
    fun `It is unhealthy when the database does not answer and says nothing more`() = runBlocking {
        // Nothing is listening there
        FactoryWithConnectionString("Server=127.0.0.1;Port=1;User ID=root;Database=fbs;Connection Timeout=2").use { factory ->
            val client = factory.createClient()

            val response = client.get("/health")

            response.assertStatus(HttpStatusCode.ServiceUnavailable)
            assertEquals("Unhealthy", response.bodyAsText())
        }
    }
}
