package app.bookaspace.app

import feign.AsyncFeign
import feign.Response
import feign.Retryer
import io.ktor.client.HttpClient
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import kotlinx.coroutines.future.future

/** Keep transport configuration and lifecycle on the application's Ktor client. */
internal fun <T> HttpClient.feignApi(type: Class<T>, baseUrl: String): T =
    AsyncFeign.builder<Any>()
        .retryer(Retryer.NEVER_RETRY)
        .client { outgoing, _, _ ->
            future {
                val incoming = request(outgoing.url()) {
                    method = HttpMethod.parse(outgoing.httpMethod().name)
                    outgoing.headers().forEach { (name, values) ->
                        if (!name.equals(HttpHeaders.ContentLength, ignoreCase = true)) headers.appendAll(name, values)
                    }
                    outgoing.body()?.let { setBody(it) }
                }
                Response.builder()
                    .request(outgoing)
                    .status(incoming.status.value)
                    .reason(incoming.status.description)
                    .headers(incoming.headers.entries().associate { it.key to it.value })
                    .body(incoming.bodyAsBytes())
                    .build()
            }
        }
        .target(type, baseUrl)

internal fun Response.text(): String = use { body()?.asReader(charset())?.readText().orEmpty() }
