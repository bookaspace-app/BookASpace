package app.bookaspace.fbs.ratelimiting

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.http.ClientConnection
import io.ktor.server.application.ApplicationCall
import java.net.InetAddress

/** An address range such as `10.0.0.0/8` or `fc00::/7` (`IPNetwork`). */
class IpNetwork private constructor(private val prefix: ByteArray, private val bits: Int) {
    /** Whether [address] is in the range. An IPv4 address that arrives as an IPv4-mapped IPv6 one is the IPv4 one. */
    fun contains(address: InetAddress): Boolean {
        val bytes = normalize(address)
        if (bytes.size != prefix.size) return false
        val whole = bits / 8
        for (i in 0 until whole) if (bytes[i] != prefix[i]) return false
        val rest = bits % 8
        if (rest == 0) return true
        val mask = (0xFF shl (8 - rest)) and 0xFF
        return (bytes[whole].toInt() and mask) == (prefix[whole].toInt() and mask)
    }

    companion object {
        /** Reads `10.0.0.0/8`. Throws [IllegalArgumentException] for what isn't one. */
        fun parse(text: String): IpNetwork {
            val parts = text.trim().split('/')
            require(parts.size == 2) { "'$text' is not an address range such as 10.0.0.0/8." }
            val address = parseAddress(parts[0]) ?: throw IllegalArgumentException("'$text' is not an address range such as 10.0.0.0/8.")
            val bits = parts[1].toIntOrNull()
            val bytes = normalize(address)
            require(bits != null && bits in 0..bytes.size * 8) { "'$text' is not an address range such as 10.0.0.0/8." }
            return IpNetwork(bytes, bits)
        }

        private fun normalize(address: InetAddress): ByteArray {
            val bytes = address.address
            // ::ffff:a.b.c.d is a.b.c.d
            if (bytes.size == 16 && (0 until 10).all { bytes[it] == 0.toByte() } && bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()) return bytes.copyOfRange(12, 16)
            return bytes
        }

        /** An address written as text, which is never looked up in DNS: null if it isn't one. */
        fun parseAddress(text: String): InetAddress? {
            val trimmed = text.trim().removePrefix("[").removeSuffix("]")
            val v4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
            if (!v4.matches(trimmed) && !trimmed.contains(':')) return null
            // Only literals get here, so nothing is resolved
            return try {
                InetAddress.getByName(trimmed)
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * Believes `X-Forwarded-For` and `X-Forwarded-Proto` only from a proxy in a private range, such as Coolify's, and from nowhere else, so somebody
 * reaching the API directly can't say they are somebody else. With the proxy there, the address that is used is the last one in the header, which
 * is the one the proxy saw (`ForwardedHeaders:ForwardLimit`, 1 unless the configuration says more, is how many proxies in a chain are believed one after the other).
 * `ForwardedHeaders:TrustedNetworks` replaces the private ranges.
 *
 * It is the first thing a request goes through, so that what comes after sees the client's address. Before it, the address is the proxy's.
 *
 * @param remoteAddress Where the connection came from, for a test that can't choose (see `AppOverrides.remoteAddress`).
 */
class TrustedForwardedHeaders(
    private val networks: List<IpNetwork>,
    private val forwardLimit: Int,
    private val remoteAddress: ((ApplicationCall) -> String?)? = null,
) {
    /** Works out the client's address and scheme, which [app.bookaspace.fbs.http.clientAddress] and [app.bookaspace.fbs.http.clientScheme] then give. */
    fun apply(call: ApplicationCall) {
        var address = remoteAddress?.invoke(call) ?: call.request.local.remoteAddress
        var scheme = call.request.local.scheme
        var current = IpNetwork.parseAddress(address)

        val forwardedFor = entries(call, "X-Forwarded-For")
        val forwardedProto = entries(call, "X-Forwarded-Proto")
        var index = 0
        while (index < forwardLimit && (index < forwardedFor.size || index < forwardedProto.size)) {
            // Only a proxy that is known is believed, and then only for the one entry it added
            if (current == null || networks.none { it.contains(current) }) break
            if (index < forwardedFor.size) {
                val entry = forwardedFor[forwardedFor.size - 1 - index]
                val parsed = parseEndpoint(entry) ?: break
                address = parsed.second
                current = parsed.first
            }

            if (index < forwardedProto.size) {
                val proto = forwardedProto[forwardedProto.size - 1 - index]
                if (proto.isNotEmpty()) scheme = proto
            }

            index++
        }

        call.attributes.put(ClientConnection.ADDRESS, address)
        call.attributes.put(ClientConnection.SCHEME, scheme)
    }

    private fun entries(call: ApplicationCall, header: String): List<String> =
        call.request.headers.getAll(header).orEmpty().flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }

    /** `1.2.3.4`, `1.2.3.4:5678`, `[::1]` or `[::1]:5678`: the address, and how it is written back. */
    private fun parseEndpoint(entry: String): Pair<InetAddress, String>? {
        val host =
            when {
                entry.startsWith("[") -> entry.substringAfter('[').substringBefore(']')
                entry.count { it == ':' } == 1 -> entry.substringBefore(':')
                else -> entry
            }
        val parsed = IpNetwork.parseAddress(host) ?: return null
        return parsed to (parsed.hostAddress.substringBefore('%'))
    }

    companion object {
        /** The ranges the proxy in front of the API can be at, which is the only place forwarded headers are believed from. */
        val PRIVATE_NETWORKS = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8", "fc00::/7", "::1/128")

        fun from(config: Configuration, remoteAddress: ((ApplicationCall) -> String?)?): TrustedForwardedHeaders {
            val configured = config.getArray("ForwardedHeaders:TrustedNetworks")
            val networks = (if (configured.isNotEmpty()) configured else PRIVATE_NETWORKS).map { IpNetwork.parse(it) }
            return TrustedForwardedHeaders(networks, config.getInt("ForwardedHeaders:ForwardLimit", 1), remoteAddress)
        }
    }
}
