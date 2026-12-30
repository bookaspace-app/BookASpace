package app.bookaspace.testing

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Duration
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What a token is signed with, when that isn't Clerk's key. */
sealed interface SigningKey {
    class Rsa(val pair: KeyPair, val keyId: String = "test-key-1") : SigningKey

    class Secret(val bytes: ByteArray) : SigningKey
}

/** Stands in for Clerk: makes the keys the API is told to trust, and session tokens signed with them. */
class ClerkTestIssuer : AutoCloseable {
    private val pair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    val keyId: String = "test-key-1"

    /** Clerk's keys are served on a port of this machine, as they are by Clerk's Frontend API: `bookaspace.clerk.jwksUrl` is set to this. */
    private val server: HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/jwks.json") { exchange ->
                val body = jwksJson.toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }

    val jwksUrl: String get() = "http://127.0.0.1:${server.address.port}/jwks.json"

    override fun close() = server.stop(0)

    /** The public key, as Clerk publishes it. */
    val jwksJson: String
        get() {
            val key = pair.public as RSAPublicKey
            fun b64(n: java.math.BigInteger): String {
                var bytes = n.toByteArray()
                if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes = bytes.copyOfRange(1, bytes.size)
                return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            }

            return buildJsonObject {
                put(
                    "keys",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("kty", "RSA")
                                put("kid", keyId)
                                put("use", "sig")
                                put("alg", "RS256")
                                put("n", b64(key.modulus))
                                put("e", b64(key.publicExponent))
                            },
                        ),
                    ),
                )
            }.toString()
        }

    /**
     * A session token the way Clerk makes them, unless told otherwise.
     *
     * @param validFor How long it is good for from now; negative is one that has expired already.
     * @param signWith Another key than Clerk's (a token signed with it must not be accepted).
     * @param type What the token says it is (`typ`): `at+jwt` for an OAuth access token.
     * @param audience What it is for (`aud`), which a session token does not say.
     * @param algorithm `RS256`, or for a token that must be refused `RS512`, `HS256` (with a [SigningKey.Secret]) or `none`.
     */
    fun token(
        userId: String,
        email: String? = "someone@example.com",
        name: String? = "Some One",
        authorizedParty: String? = APP,
        issuer: String = ISSUER,
        validFor: Duration? = null,
        signWith: SigningKey? = null,
        algorithm: String = "RS256",
        type: String = "JWT",
        audience: String? = null,
    ): String {
        val now = Instant.now()
        val lifetime = validFor ?: Duration.ofMinutes(1)
        val payload = buildJsonObject {
            if (type == "JWT") put("sid", "sess_test") else put("client_id", "https://assistant.test.example/client.json")
            if (audience != null) put("aud", audience)
            if (authorizedParty != null) put("azp", authorizedParty)
            if (email != null) put("email", email)
            if (name != null) put("name", name)
            put("iss", issuer)
            put("sub", userId)
            put("iat", now.epochSecond)
            // A token that has already expired needs to start before it ends
            put("nbf", (if (lifetime.isNegative) now.plus(lifetime).minusSeconds(60) else now).epochSecond)
            put("exp", now.plus(lifetime).epochSecond)
        }

        val key = signWith ?: SigningKey.Rsa(pair, keyId)
        val header = buildJsonObject {
            put("alg", algorithm)
            put("typ", type)
            if (key is SigningKey.Rsa) put("kid", key.keyId)
        }

        val url = Base64.getUrlEncoder().withoutPadding()
        val signed = url.encodeToString(header.toString().toByteArray()) + "." + url.encodeToString(payload.toString().toByteArray())
        val signature: ByteArray =
            when {
                algorithm == "none" -> ByteArray(0)
                key is SigningKey.Secret -> Mac.getInstance("HmacSHA256").run {
                    init(SecretKeySpec(key.bytes, "HmacSHA256"))
                    doFinal(signed.toByteArray())
                }
                key is SigningKey.Rsa -> Signature.getInstance(if (algorithm == "RS512") "SHA512withRSA" else "SHA256withRSA").run {
                    initSign(key.pair.private)
                    update(signed.toByteArray())
                    sign()
                }
                else -> error("No key")
            }

        return "$signed.${url.encodeToString(signature)}"
    }

    /** The access token Clerk gives an AI assistant that somebody let act for them: it has nobody's name or email in it, and says which address it is for. */
    fun accessToken(userId: String, audience: String? = MCP_URL, validFor: Duration? = null, signWith: SigningKey? = null, issuer: String = ISSUER): String =
        token(userId, email = null, name = null, authorizedParty = null, issuer = issuer, validFor = validFor, signWith = signWith, type = "at+jwt", audience = audience)

    companion object {
        /** The address assistants connect to, as it is registered with Clerk. The host is the one the tests reach the API at. */
        const val MCP_URL = "http://127.0.0.1/mcp"

        const val ISSUER = "https://clerk.test.example"
        const val APP = "https://app.test.example"

        /** The signing secret of the webhook endpoint, as Clerk shows it. */
        val WEBHOOK_SECRET: String = "whsec_" + Base64.getEncoder().encodeToString(ByteArray(32) { i -> (i * 7 + 3).toByte() })

        /** The headers Svix sends with a webhook, signed the way it does unless told otherwise. */
        fun webhookHeaders(id: String, body: String, sentAt: Instant? = null, secret: String? = null): Map<String, String> {
            val timestamp = (sentAt ?: Instant.now()).epochSecond.toString()
            val key = Base64.getDecoder().decode((secret ?: WEBHOOK_SECRET).removePrefix("whsec_"))
            val signature = Base64.getEncoder().encodeToString(
                Mac.getInstance("HmacSHA256").run {
                    init(SecretKeySpec(key, "HmacSHA256"))
                    doFinal("$id.$timestamp.$body".toByteArray(Charsets.UTF_8))
                },
            )
            return mapOf("svix-id" to id, "svix-timestamp" to timestamp, "svix-signature" to "v1,$signature")
        }

        /** Keys of someone else's, which a token signed with them must not be accepted for. */
        fun anotherKey(): SigningKey = SigningKey.Rsa(KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair(), "test-key-1")
    }
}
