package app.bookaspace.http

import io.ktor.server.application.ApplicationCall
import io.ktor.util.AttributeKey

/**
 * Who a request came from and how, once the Platform slice's forwarded headers middleware has been over it (`HttpContext.Connection.RemoteIpAddress` and
 * `Request.Scheme` after `UseForwardedHeaders`): the address of the connection, or of the client a trusted proxy says it is forwarding. Before
 * that has run, or where it isn't installed, it is the connection's own.
 */
object ClientConnection {
    internal val ADDRESS = AttributeKey<String>("bookaspace.client.address")
    internal val SCHEME = AttributeKey<String>("bookaspace.client.scheme")
}

/** The address of the client, as the API believes it (see [ClientConnection]). */
val ApplicationCall.clientAddress: String
    get() = attributes.getOrNull(ClientConnection.ADDRESS) ?: request.local.remoteAddress

/** The scheme of the request, as the API believes it (`http` or `https`: behind a proxy it is the one the proxy was asked with). */
val ApplicationCall.clientScheme: String
    get() = attributes.getOrNull(ClientConnection.SCHEME) ?: request.local.scheme
