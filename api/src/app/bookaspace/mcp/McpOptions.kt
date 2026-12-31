package app.bookaspace.mcp

import kotlinx.serialization.Serializable
import java.net.URI

/**
 * The `mcp` section of the settings.
 *
 * @property resourceUrl The address AI assistants connect to, such as `https://api.example.com/mcp`, exactly as it is registered with Clerk: Clerk writes it in the
 * tokens it gives assistants (`aud`), and only a token that has it is accepted. MCP is off without it.
 */
@Serializable
class McpOptions(val resourceUrl: String? = null) {
    val enabled: Boolean get() = !resourceUrl.isNullOrBlank()

    /** The host in [resourceUrl], which is the only one `/mcp` answers to. */
    val host: String get() = URI(resourceUrl!!).host

    /** Where the metadata that says who signs people in is, as RFC 9728 has it: the well-known path goes before the path of the resource. */
    val metadataUrl: String get() = resourceUrl!!.removeSuffix(MCP_PATH) + MCP_METADATA_PATH

    init {
        if (enabled) {
            val url = URI(resourceUrl!!)
            require(url.scheme == "https" || (url.scheme == "http" && url.host in LOCAL_HOSTS)) { "MCP_RESOURCE_URL has to be an https address (or http on localhost)." }
            require(url.host != null && url.path == MCP_PATH && url.query == null && url.fragment == null) {
                "MCP_RESOURCE_URL has to be the address of the API followed by $MCP_PATH, such as https://api.example.com$MCP_PATH"
            }
        }
    }
}

/** Where the MCP endpoint is. */
const val MCP_PATH = "/mcp"

/** Where the metadata of the endpoint is. */
const val MCP_METADATA_PATH = "/.well-known/oauth-protected-resource$MCP_PATH"

private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1")
