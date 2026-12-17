package app.bookaspace.fbs.openapi

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/**
 * The OpenAPI document (`/openapi/v1.json`) and the page that shows it (Scalar's, at `/scalar`).
 *
 * The document is not generated, as nothing here can describe the endpoints: it is `openapi/v1.json` in the resources, the document the .NET version generated,
 * which the web app's client is generated from, edited by hand when an endpoint changes, and it is kept honest by a test that every route is in it and everything in it is a route.
 *
 * The page is one small HTML that loads Scalar from its CDN and points it at the document. `/scalar` goes to `/scalar/`, as it did.
 */
fun Route.apiReferenceRoutes() {
    val document: ByteArray by lazy {
        object {}.javaClass.classLoader.getResourceAsStream("openapi/v1.json")?.use { it.readBytes() } ?: throw IllegalStateException("The resource openapi/v1.json is missing.")
    }

    get("/openapi/v1.json") { call.respondBytes(document, ContentType.parse("application/json; charset=utf-8")) }
    get("/scalar") {
        if (call.request.path().endsWith("/")) {
            call.respondBytes(PAGE.toByteArray(), ContentType.Text.Html)
        } else {
            // The page's folder without its slash, which the relative addresses on it need
            call.response.header(HttpHeaders.Location, "scalar/")
            call.respond(HttpStatusCode.Found)
        }
    }
    get("/scalar/{documentName}") { call.respondBytes(PAGE.toByteArray(), ContentType.Text.Html) }
}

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

/** Whether a path is one of this, not of the API: the document, and the page. */
fun isApiReference(path: String): Boolean = path.startsWith("/openapi/") || path.equals("/scalar", true) || path.startsWith("/scalar/", true)
