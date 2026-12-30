@file:OptIn(ExperimentalKtorApi::class)

package app.bookaspace.openapi

import app.bookaspace.json.InstantSerializer
import app.bookaspace.json.OffsetDateTimeSerializer
import app.bookaspace.json.UuidSerializer
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.KotlinxSerializerJsonSchemaInference
import io.ktor.openapi.OpenApiDoc
import io.ktor.openapi.OpenApiInfo
import io.ktor.openapi.Operation
import io.ktor.openapi.Parameter
import io.ktor.openapi.ParameterType
import io.ktor.openapi.PathItem
import io.ktor.openapi.ReferenceOr
import io.ktor.server.application.Application
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.OpenApiDocSource
import io.ktor.server.routing.openapi.hide
import io.ktor.utils.io.ExperimentalKtorApi
import java.util.UUID
import kotlin.reflect.typeOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.contextual

/**
 * The OpenAPI document (`/openapi/v1.json`), which the web app's client is generated from, and the page that shows it (Scalar's, at `/scalar`).
 *
 * The document is generated from the routes that are registered, by Ktor: its compiler plugin (`compilerPlugins` in `module.yaml`) reads the code and the comments
 * of the endpoints, and what it can't tell is said on the route (`Describe.kt`). As the routes of organisations and accounts are only registered when Clerk is
 * turned on, they are only in the document then. A route that isn't for the web app is left out with `hide()`.
 *
 * The page is one small HTML that loads Scalar from its CDN and points it at the document. `/scalar` goes to `/scalar/`.
 */
fun Route.apiReferenceRoutes() {
    // Made once, when it is first asked for, as every route is registered by then
    val document by lazy { application.openApiDocument() }

    get("/openapi/v1.json") { call.respondText(document, ContentType.Application.Json) }.hide()
    get("/scalar") {
        if (call.request.path().endsWith("/")) {
            call.respondBytes(PAGE.toByteArray(), ContentType.Text.Html)
        } else {
            // The page's folder without its slash, which the relative addresses on it need
            call.response.header(HttpHeaders.Location, "scalar/")
            call.respond(HttpStatusCode.Found)
        }
    }.hide()
    get("/scalar/{documentName}") { call.respondBytes(PAGE.toByteArray(), ContentType.Text.Html) }.hide()
}

private fun Application.openApiDocument(): String =
    OpenApiDocSource.Routing(
        schemaInference = schemaInference,
        serializeModel = { Json.encodeToString(it.finished()) },
    ).read(this, OpenApiDoc(info = OpenApiInfo("BookASpace API", "1.0.0"))).content

/** Schemas from the serializers, with the formats of the types that are text in JSON. */
private val schemaInference =
    KotlinxSerializerJsonSchemaInference(
        SerializersModule {
            contextual(UuidSerializer)
            contextual(InstantSerializer)
            contextual(OffsetDateTimeSerializer)
        },
    ) { type ->
        when (type.serialName.trimEnd('?')) {
            UuidSerializer.descriptor.serialName -> "uuid"
            InstantSerializer.descriptor.serialName, OffsetDateTimeSerializer.descriptor.serialName -> "date-time"
            else -> null
        }
    }

/** The document with what is the same for every operation: its name, and that an `{id}` in an address is a UUID (`call.uuid("id")`). */
private fun OpenApiDoc.finished(): OpenApiDoc =
    copy(paths = paths.mapValues { (path, item) -> item.mapValue { it.finished(path) } })

private fun PathItem.finished(path: String): PathItem {
    fun Parameter.finished() = if (`in` == ParameterType.path && name == "id") copy(schema = ReferenceOr.Value(schemaInference.buildSchema(typeOf<UUID>()))) else this
    fun Operation.finished(method: String) =
        copy(
            operationId = operationId ?: operationId(method, path),
            summary = summary?.ifEmpty { null },
            parameters = parameters?.map { parameter -> parameter.mapValue { it.finished() } },
        )
    return copy(get = get?.finished("Get"), post = post?.finished("Post"), put = put?.finished("Put"), delete = delete?.finished("Delete"), patch = patch?.finished("Patch"))
}

/**
 * What an operation is called when its route doesn't say (`named`), from its address: `PUT /t/{slug}/teams/{id}` is `OrgTeamsByIdPutEndpoint`. The web app's client
 * is named after it (`usePutOrgTeamsById`), so changing how this is made renames the client.
 */
internal fun operationId(method: String, path: String): String {
    val inOrganisation = path == "/t/{slug}" || path.startsWith("/t/{slug}/")
    val segments = (if (inOrganisation) path.removePrefix("/t/{slug}") else path).split('/').filter { it.isNotEmpty() }
    val name = segments.joinToString("") { segment ->
        if (segment.startsWith('{')) "By" + segment.trim('{', '}').pascalCase() else segment.pascalCase()
    }
    return (if (inOrganisation) "Org" else "") + name + method + "Endpoint"
}

private fun String.pascalCase(): String = split('-').joinToString("") { word -> word.replaceFirstChar(Char::uppercaseChar) }

private const val PAGE =
    """<!doctype html>
<html>
<head>
    <title>Scalar API Reference</title>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1" />
</head>
<body>
    <div id="app"></div>
    <script src="https://cdn.jsdelivr.net/npm/@scalar/api-reference"></script>
    <script>Scalar.createApiReference('#app', { url: '/openapi/v1.json' })</script>
</body>
</html>"""
