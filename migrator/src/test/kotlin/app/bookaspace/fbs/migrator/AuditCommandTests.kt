package app.bookaspace.fbs.migrator

import app.bookaspace.fbs.migrator.commands.SuspendCommand
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.json
import io.ktor.http.HttpStatusCode
import io.ktor.client.request.get
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** The part of `AuditTests` that runs the migrator's `suspend` and `unsuspend` commands (the other tests of the audit trail are the API's). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuditCommandTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    @Test
    fun `Whoever runs the system suspending it is written down without an actor`() = runBlocking {
        val org = factory.createOrg()
        val command = SuspendCommand(factory.db)

        command.suspend(org.slug)
        command.suspend(org.slug)
        command.unsuspend(org.slug)

        val response = org.admin.get("/t/${org.slug}/Audit")
        response.assertStatus(HttpStatusCode.OK)
        val entries = response.json().items()
        assertEquals(listOf("tenant.unsuspended", "tenant.suspended", "tenant.created"), entries.map { it.str("action")!! })
        // The organisation was made by its founder, and suspended by nobody in it
        assertTrue(entries.take(2).all { it["actor"] is JsonNull })
    }
}
