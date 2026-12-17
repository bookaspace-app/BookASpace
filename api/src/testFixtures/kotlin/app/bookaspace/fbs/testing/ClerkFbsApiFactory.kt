package app.bookaspace.fbs.testing

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.data.legacy.Tenants
import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.data.entities.FacilityUnitAccess
import app.bookaspace.fbs.data.legacy.Facilities
import app.bookaspace.fbs.data.legacy.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.OrgUnit
import app.bookaspace.fbs.data.legacy.Units
import app.bookaspace.fbs.telemetry.FbsMetrics
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import java.time.Clock
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The API with signing in with Clerk on, as well as the phone number the tests otherwise use. */
class ClerkFbsApiFactory(metrics: FbsMetrics? = null, clock: Clock? = null) : DatabaseFbsApiFactory(metrics, clock) {
    val clerk = ClerkTestIssuer()

    /** A client signed in as the person with the Clerk user ID, which is closed with the factory. */
    fun clientFor(userId: String, name: String? = "Some One"): HttpClient = clientSignedInAs(userId, "$userId@example.com", name)

    /** An organisation made the way anyone would, through the API, by someone who is then its admin. */
    suspend fun createOrg(founderName: String = "Founder", orgName: String = "Test Org"): TestOrg {
        val founder = clientFor(newUserId(), founderName)
        val slug = newSlug()
        val response = founder.postJson("/Tenants", """{"name":"$orgName","slug":"$slug","timeZone":"Asia/Singapore"}""")
        check(response.status.value in 200..299) { "Making the organisation failed: ${response.status} ${response.bodyAsText()}" }
        val id = db.queryOne("SELECT Id FROM Tenant WHERE Slug = ?", slug) { it.uuid(1) }!!
        return TestOrg(this, slug, id, founder)
    }

    suspend fun accountIdOf(client: HttpClient): UUID =
        UUID.fromString(Json.parseToJsonElement(client.get("/Me").bodyAsText()).jsonObject.getValue("id").jsonPrimitive.content)

    /** A client signed in with a token for the person. Closed with the factory. */
    fun clientSignedInAs(userId: String, email: String? = "someone@example.com", name: String? = "Some One"): HttpClient {
        val token = clerk.token(userId, email, name)
        val baseUrl = app.baseUrl
        val client = HttpClient(CIO) {
            followRedirects = false
            expectSuccess = false
            install(HttpTimeout) { requestTimeoutMillis = 60_000 }
            defaultRequest {
                url(baseUrl)
                header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
        register(client)
        return client
    }

    override fun onClose() {
        super.onClose()
        clerk.close()
    }

    override fun configure() {
        super.configure()
        useSetting("Clerk:Issuer", ClerkTestIssuer.ISSUER)
        useSetting("Clerk:AuthorizedParties:0", ClerkTestIssuer.APP)
        useSetting("Clerk:JwksUrl", clerk.jwksUrl)
        useSetting("Clerk:WebhookSecret", ClerkTestIssuer.WEBHOOK_SECRET)
    }

    companion object {
        fun newUserId(): String = "user_${UUID.randomUUID().toString().replace("-", "")}"

        fun newSlug(): String = "org-${UUID.randomUUID().toString().replace("-", "")}".substring(0, 20)
    }
}

/** An organisation made for a test, and its founder, who is its admin. */
class TestOrg(private val factory: ClerkFbsApiFactory, val slug: String, val tenantId: UUID, val admin: HttpClient) {
    /**
     * Someone signed in who belongs to the organisation, made one the way an invite would, for tests that aren't about how they got in.
     * Returns their client and their member id.
     */
    suspend fun addMember(
        name: String = "A Member",
        role: MemberRole = MemberRole.Member,
        status: MemberStatus = MemberStatus.Active,
        unitId: UUID? = null,
        phone: String? = null,
    ): Pair<HttpClient, UUID> {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), name)
        val accountId = factory.accountIdOf(client)
        val id = UUID.randomUUID()
        factory.db.insert(
            TenantMembers,
            TenantMember(id = id, tenantId = tenantId, userId = accountId, displayName = name, role = role, status = status, unitId = unitId, phone = phone),
        )
        return client to id
    }

    suspend fun addFacility(name: String, availableToAll: Boolean = true, vararg unitIds: UUID): UUID {
        val id = UUID.randomUUID()
        factory.db.insert(Facilities, Facility(id = id, tenantId = tenantId, name = name, availableToAll = availableToAll))
        for (unitId in unitIds) {
            factory.db.insert(FacilityUnitAccesses, FacilityUnitAccess(id = UUID.randomUUID(), tenantId = tenantId, facilityId = id, unitId = unitId))
        }

        return id
    }

    suspend fun addUnit(name: String): UUID {
        val id = UUID.randomUUID()
        factory.db.insert(Units, OrgUnit(id = id, tenantId = tenantId, name = name))
        return id
    }
}
