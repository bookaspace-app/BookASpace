package app.bookaspace.mcp

import app.bookaspace.accounts.Account
import app.bookaspace.app.CoreServices
import app.bookaspace.http.Invalid
import app.bookaspace.http.Refusal
import app.bookaspace.json.OffsetDateTimeSerializer
import app.bookaspace.json.UuidSerializer
import app.bookaspace.tenancy.TenantAccessResult
import app.bookaspace.tenancy.TenantContext
import app.bookaspace.tenancy.tenantAccess
import io.ktor.openapi.JsonSchema.SchemaType
import io.ktor.openapi.JsonType
import io.ktor.openapi.KotlinxSerializerJsonSchemaInference
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import java.time.DateTimeException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.serializer
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("app.bookaspace.mcp")

/** Adds tools to [server], which run as [account]. */
internal class Tools(val server: Server, val core: CoreServices, val account: suspend () -> Account) {
    /** Adds a tool that takes an [A], which its schema is made from, and gives an [R]. */
    inline fun <reified A, reified R> tool(name: String, title: String, description: String, annotations: ToolAnnotations, noinline run: suspend (A) -> R) =
        server.addTool(name, description, toolSchema(typeOf<A>()), title, toolAnnotations = annotations) { request ->
            runTool(name, request.arguments ?: JsonObject(emptyMap()), serializer<A>(), serializer<R>(), run)
        }

    /** Adds a tool that does something in one organisation, which only runs if the person can use it. */
    inline fun <reified A : InOrganization, reified R> organizationTool(
        name: String,
        title: String,
        description: String,
        annotations: ToolAnnotations,
        noinline run: suspend CoreServices.(TenantContext, A) -> R,
    ) = tool<A, R>(name, title, description, annotations) { core.run(core.organization(account(), it.organization), it) }
}

internal suspend fun CoreServices.organization(account: Account, slug: String): TenantContext =
    when (val access = tenantAccess(account, slug)) {
        is TenantAccessResult.Granted -> access.context
        is TenantAccessResult.NotFound -> throw Refusal(404, "organization-unknown", "There is no such organization. list_organizations has those the person is in.", "organization")
        is TenantAccessResult.Refused -> throw Refusal(403, access.code, access.detail, "organization")
    }

private val schemas = ConcurrentHashMap<KType, ToolSchema>()

/** What an assistant is told a tool takes: made from the class it is read into, once, as the server is made for every request. */
internal fun toolSchema(arguments: KType): ToolSchema =
    schemas.computeIfAbsent(arguments) {
        val schema = KotlinxSerializerJsonSchemaInference(EmptySerializersModule()) { formats[it.serialName.removeSuffix("?")] }.buildSchema(arguments)
        val properties = schema.properties.orEmpty().mapValues { (_, property) -> property.mapValue { it.copy(type = it.type.withoutNull()) } }
        ToolSchema(properties = resultJson.encodeToJsonElement(properties).jsonObject, required = schema.required)
    }

private val formats = mapOf(UuidSerializer.descriptor.serialName to "uuid", OffsetDateTimeSerializer.descriptor.serialName to "date-time")

/** An argument that can be null is one that can be left out. An assistant that was told it can send null would take that for a way to clear something. */
private fun SchemaType?.withoutNull(): SchemaType? = if (this is SchemaType.AnyOf) (types - JsonType.NULL).single() else this

/** A name that isn't known is refused, not ignored: an assistant that got one wrong would otherwise think it had been listened to. */
private val argumentsJson = Json { ignoreUnknownKeys = false }

/** Leaves out what is null, which is only more to read. */
private val resultJson = Json { encodeDefaults = true; explicitNulls = false }

/** Runs a tool. What is refused is a result that says why, so that the assistant can put it right or tell the person, and nothing is said of what went wrong here. */
internal suspend fun <A, R> runTool(name: String, arguments: JsonObject, argumentsOf: KSerializer<A>, resultOf: KSerializer<R>, run: suspend (A) -> R): CallToolResult =
    try {
        val result = resultJson.encodeToJsonElement(resultOf, run(read(argumentsOf, arguments))).jsonObject
        CallToolResult(listOf(TextContent(result.toString())), structuredContent = result)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Refusal) {
        refused("${e.detail} (${e.code})")
    } catch (e: Invalid) {
        refused(e.errors.joinToString("\n"))
    } catch (e: Exception) {
        log.error("The tool {} failed", name, e)
        refused("Something went wrong. Try again in a moment.")
    }

private fun <A> read(serializer: KSerializer<A>, arguments: JsonObject): A =
    try {
        argumentsJson.decodeFromJsonElement(serializer, arguments)
    } catch (e: IllegalArgumentException) { // an ID that isn't one, and all that the serializer finds wrong
        throw Invalid("arguments", e.message ?: "They could not be read.")
    } catch (e: DateTimeException) {
        throw Invalid("arguments", "${e.message}. Times are ISO 8601 with an offset, such as 2026-01-31T14:00:00+08:00.")
    }

private fun refused(reason: String) = CallToolResult(listOf(TextContent(reason)), isError = true)
