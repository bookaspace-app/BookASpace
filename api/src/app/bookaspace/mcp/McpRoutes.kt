package app.bookaspace.mcp

import app.bookaspace.app.CoreServices
import app.bookaspace.auth.ClerkAccessTokens
import app.bookaspace.auth.bearerToken
import app.bookaspace.telemetry.tags
import app.bookaspace.tenancy.account
import app.bookaspace.tenancy.currentAccount
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.Hook
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.application.isHandled
import io.ktor.server.auth.authentication
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.modelcontextprotocol.kotlin.sdk.server.DnsRebindingProtection
import io.modelcontextprotocol.kotlin.sdk.server.mcpStatelessStreamableHttp
import io.modelcontextprotocol.kotlin.sdk.types.JSONRPCMessage
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** What assistants ask Clerk for. Clerk wants something to be asked for, and nothing here depends on it: what somebody can do is decided by who they are in each organisation. */
private const val SCOPE = "profile"

/** Who signs people in for the endpoint (RFC 9728), which is how an assistant that was only given its address finds Clerk. */
@Serializable
private class ProtectedResource(
    val resource: String,
    @SerialName("authorization_servers") val authorizationServers: List<String>,
    @SerialName("scopes_supported") val scopesSupported: List<String>,
    @SerialName("bearer_methods_supported") val bearerMethodsSupported: List<String>,
    @SerialName("resource_name") val resourceName: String,
)

/**
 * `/mcp`, where AI assistants connect with the Model Context Protocol to do for somebody what they could do themselves (the tools are in [mcpServer]), and the
 * metadata that tells them to sign the person in with Clerk. Only there when `MCP_RESOURCE_URL` is set.
 *
 * Nothing is kept between requests, so any instance can answer any of them. Every one has to have a token (see [ClerkAccessTokens]), including those that only
 * list the tools.
 */
fun Application.mcpRoutes(core: CoreServices) {
    val options = core.settings.mcp
    if (!options.enabled) return

    routing {
        get(MCP_METADATA_PATH) {
            call.respond(
                ProtectedResource(
                    resource = options.resourceUrl!!,
                    authorizationServers = listOf(core.settings.clerk.issuer!!.trimEnd('/')),
                    scopesSupported = listOf(SCOPE),
                    bearerMethodsSupported = listOf("header"),
                    resourceName = "BookASpace",
                ),
            )
        }

        // The library makes its routes at the root of the application, so they can't be put inside `authenticate { }`. They are on this same route, though, and
        // what is installed on it runs before them.
        route(MCP_PATH) {
            install(DnsRebindingProtection) { allowedHosts = listOf(options.host) }
            install(McpAccess) { this.core = core }
            install(McpMessages)
        }
    }

    mcpStatelessStreamableHttp(MCP_PATH, enableDnsRebindingProtection = false) {
        val call = call
        mcpServer(core) { call.account(core) }
    }
}

private class McpAccessConfig {
    lateinit var core: CoreServices
}

/** Lets in a request with an access token for this endpoint, of somebody whose account has not been deleted. Anything else is a 401 that says where to sign in. */
private val McpAccess =
    createRouteScopedPlugin("McpAccess", ::McpAccessConfig) {
        val core = pluginConfig.core
        val options = core.settings.mcp
        val tokens = ClerkAccessTokens(core.clerkKeys, core.settings.clerk.issuer!!.trimEnd('/'), options.resourceUrl!!)

        onCall { call ->
            if (call.isHandled) return@onCall

            val principal = call.bearerToken()?.let { tokens.verify(it) }
            if (principal != null) {
                call.authentication.principal(principal)
                if (call.currentAccount(core).get() != null) return@onCall
            }

            // A request with no token at all is not a token that was refused
            val sent = call.request.headers[HttpHeaders.Authorization] != null
            if (sent) core.metrics.authFailures.add(1, tags("reason" to "mcp"))
            val error = if (sent) "error=\"invalid_token\", " else ""
            call.response.header(HttpHeaders.WWWAuthenticate, "Bearer ${error}resource_metadata=\"${options.metadataUrl}\", scope=\"$SCOPE\"")
            call.respond(HttpStatusCode.Unauthorized)
        }
    }

/**
 * Writes the library's messages the way the protocol has them, without what is null. The JSON of the rest of the API has the nulls in it, and Ktor does not let
 * a route have content negotiation of its own, so this comes before it.
 */
private val McpMessages =
    createRouteScopedPlugin("McpMessages") {
        on(BeforeSending) { body ->
            when {
                body is JSONRPCMessage -> McpJson.encodeToString(JSONRPCMessage.serializer(), body)
                body is List<*> && body.isNotEmpty() && body.all { it is JSONRPCMessage } ->
                    McpJson.encodeToString(ListSerializer(JSONRPCMessage.serializer()), body.filterIsInstance<JSONRPCMessage>())
                else -> null
            }?.let { TextContent(it, ContentType.Application.Json) }
        }
    }

/** Before anything else has looked at what is being answered. What the handler gives back is sent instead, if it is something. */
private object BeforeSending : Hook<(Any) -> Any?> {
    override fun install(pipeline: ApplicationCallPipeline, handler: (Any) -> Any?) {
        pipeline.sendPipeline.intercept(ApplicationSendPipeline.Before) { body -> handler(body)?.let { proceedWith(it) } }
    }
}
