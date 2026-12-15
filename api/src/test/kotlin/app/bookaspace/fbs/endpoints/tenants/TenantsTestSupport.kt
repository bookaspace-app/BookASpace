package app.bookaspace.fbs.endpoints.tenants

import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.TestOrg
import app.bookaspace.fbs.testing.json
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import java.util.UUID
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Small helpers for reading JSON in the tests of the Tenants slice. */
internal operator fun JsonElement.get(name: String): JsonElement = jsonObject.getValue(name)

internal fun JsonElement.str(name: String): String? = jsonObject.getValue(name).let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.content }

internal fun JsonElement.guid(name: String): UUID = UUID.fromString(jsonObject.getValue(name).jsonPrimitive.content)

internal fun JsonElement.bool(name: String): Boolean = jsonObject.getValue(name).jsonPrimitive.boolean

internal fun JsonElement.int(name: String): Int = jsonObject.getValue(name).jsonPrimitive.int

internal fun JsonElement.items(): List<JsonElement> = jsonArray.toList()

internal fun JsonElement.guids(name: String): List<UUID> = get(name).items().map { UUID.fromString(it.jsonPrimitive.content) }

internal fun JsonElement.isJsonNull(name: String): Boolean = jsonObject.getValue(name) is kotlinx.serialization.json.JsonNull

/** `"name": value` for an anonymous object that is serialised: null and numbers are written bare, text is quoted. */
internal fun jsonOf(vararg fields: Pair<String, Any?>): String =
    fields.joinToString(",", "{", "}") { (k, v) ->
        val value =
            when (v) {
                null -> "null"
                is String -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                is Iterable<*> -> v.joinToString(",", "[", "]") { "\"$it\"" }
                else -> v.toString()
            }
        "\"$k\":$value"
    }

internal suspend fun HttpResponse.id(): UUID = json().guid("id")

internal suspend fun HttpClient.getJson(url: String): JsonElement = get(url).json()

internal suspend fun HttpResponse.text(): String = bodyAsText()

internal fun HttpResponse.mediaType(): String? = headers["Content-Type"]?.substringBefore(';')?.trim()


/** The organisation's facility names, ordered. */
internal suspend fun ClerkFbsApiFactory.facilityNames(org: TestOrg): List<String> =
    db.query("SELECT Name FROM Facility WHERE TenantId = ?", org.tenantId) { it.string(1) }

/** `EnsureSuccessStatusCode`: any 2xx. */
internal suspend fun HttpResponse.ensureSuccess(): HttpResponse {
    check(status.value in 200..299) { "Expected a success status but found $status: ${bodyAsText()}" }
    return this
}
