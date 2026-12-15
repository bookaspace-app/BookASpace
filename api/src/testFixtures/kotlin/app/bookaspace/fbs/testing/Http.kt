package app.bookaspace.fbs.testing

import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** `PostAsJsonAsync`: the body is JSON text. */
suspend fun HttpClient.postJson(url: String, body: String): HttpResponse =
    post(url) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

/** `PutAsJsonAsync` */
suspend fun HttpClient.putJson(url: String, body: String): HttpResponse =
    put(url) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

/** `DeleteAsync` */
suspend fun HttpClient.deleteIt(url: String): HttpResponse = delete(url)

/** The body, as JSON (`ReadFromJsonAsync<JsonElement>`). */
suspend fun HttpResponse.json(): JsonElement = Json.parseToJsonElement(bodyAsText())

/**
 * Like asserting the status code, but a failure shows the response body, such as the validation errors. (`HasStatus`)
 */
suspend fun HttpResponse.assertStatus(expected: HttpStatusCode) {
    if (status.value != expected.value) fail("Expected status code ${expected.value} but found ${status.value}: ${bodyAsText()}")
}
