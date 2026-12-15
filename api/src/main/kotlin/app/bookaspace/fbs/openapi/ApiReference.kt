package app.bookaspace.fbs.openapi

import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import io.ktor.http.ContentType
import io.ktor.server.request.path
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

/**
 * The OpenAPI document (`/openapi/v1.json`) and the page that shows it (Scalar's, at `/scalar`).
 *
 * The document is not generated, as nothing here can describe the endpoints: it is `openapi/v1.json` in the resources, the document the .NET version generated,
 * which the web app's client is generated from, edited by hand when an endpoint changes, and it is kept honest by a test that every route is in it and everything in it is a route.
 *
 * The page is Scalar's, at `/scalar/{document}` (`/scalar` goes to `/scalar/`, which is the `v1` document), with the three files its page loads
 * (`scalar.js`, `scalar.aspnetcore.js` and `favicon.svg`) as they were served, kept compressed, which is sent as it is to whoever accepts gzip.
 */
class ApiReference {
    private val document: ByteArray by lazy { resource("openapi/v1.json") }

    private class Asset(val contentType: ContentType, val gzipped: ByteArray, val etag: String) {
        val plain: ByteArray by lazy { GZIPInputStream(ByteArrayInputStream(gzipped)).readBytes() }
    }

    private val assets: Map<String, Asset> by lazy {
        mapOf(
            "scalar.js" to asset("scalar.js", "text/javascript", "W/\"a0a537f9e498ec7c\""),
            "scalar.aspnetcore.js" to asset("scalar.aspnetcore.js", "text/javascript", "W/\"c926213dd6abaa0c\""),
            "favicon.svg" to asset("favicon.svg", "image/svg+xml", "W/\"9d1ed77b3e42cd68\""),
        )
    }

    fun register(r: Routes) {
        r.anonymous {
            get("/openapi/v1.json") { sendBytes(document, JSON) }
            get("/scalar") { page() }
            // Before the page of a document, which any other name is
            for ((file, asset) in assets) get("/scalar/$file") { send(asset) }
            get("/scalar/{documentName}") { page() }
        }
    }

    /** What the page loads: not kept by anyone ([etag] is asked about every time), and the compressed file as it is for whoever accepts that. */
    private suspend fun EndpointContext<NoRequest>.send(asset: Asset) {
        setHeader("Cache-Control", "no-cache")
        setHeader("ETag", asset.etag)
        setHeader("Vary", "Accept-Encoding")
        if (header("If-None-Match")?.split(',')?.any { it.trim() == asset.etag || it.trim() == "*" } == true) {
            sendStatus(304)
            return
        }

        val gzip = header("Accept-Encoding").orEmpty().split(',').map { it.trim() }.any { encoding ->
            val name = encoding.substringBefore(';').trim()
            (name.equals("gzip", true) || name == "*") && !Regex("""(?i);\s*q\s*=\s*0(\.0*)?\s*$""").containsMatchIn(encoding)
        }
        if (gzip) {
            setHeader("Content-Encoding", "gzip")
            sendBytes(asset.gzipped, asset.contentType)
        } else {
            sendBytes(asset.plain, asset.contentType)
        }
    }

    private suspend fun EndpointContext<NoRequest>.page() {
        val path = call.request.path()
        // `/scalar` is the page's folder without its slash, which the relative addresses on it need
        if (path.trimEnd('/').equals("/scalar", ignoreCase = true) && !path.endsWith("/")) {
            setHeader("Location", "scalar/")
            sendStatus(302)
            return
        }

        val documentName = scope.routeValues["documentName"] ?: "v1"
        val configuration = """{"favicon":"favicon.svg","_integration":"dotnet","sources":[{"title":${jsonString(documentName)},"url":${jsonString("openapi/$documentName.json")}}]}"""
        val html =
            """<!doctype html>
<html>
<head>
    <title>Scalar API Reference</title>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1" />
    
</head>
<body>
    
    <div id="app"></div>
    <script src="scalar.js"></script>
    <script type="module" src="scalar.aspnetcore.js"></script>
    <script type="module">
        import { initialize } from './scalar.aspnetcore.js'
        initialize(
        '${escapeDataString(path)}',
        false,
        $configuration,
        '')
    </script>
</body>
</html>"""
        sendBytes(html.toByteArray(Charsets.UTF_8), ContentType.Text.Html)
    }

    private fun asset(file: String, type: String, etag: String) = Asset(ContentType.parse(type), resource("scalar/$file.gz"), etag)

    private fun resource(name: String): ByteArray =
        ApiReference::class.java.classLoader.getResourceAsStream(name)?.use { it.readBytes() } ?: throw IllegalStateException("The resource $name is missing.")

    /** `Uri.EscapeDataString` */
    private fun escapeDataString(text: String): String {
        val out = StringBuilder()
        for (b in text.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt().toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "-._~") out.append(c) else out.append('%').append("%02X".format(b.toInt() and 0xFF))
        }
        return out.toString()
    }

    /** A JSON string as `System.Text.Json` writes it by default: what could be taken for HTML, and anything not ASCII, is `\uXXXX`. */
    private fun jsonString(text: String): String {
        val out = StringBuilder("\"")
        for (c in text) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c == '\b' -> out.append("\\b")
                c == '\u000C' -> out.append("\\f")
                c < ' ' || c > '~' || c in "<>&'+`" -> out.append("\\u%04X".format(c.code))
                else -> out.append(c)
            }
        }
        return out.append('"').toString()
    }

    companion object {
        private val JSON = ContentType.parse("application/json; charset=utf-8")

        /** Whether a path is one of this, not of the API: the document, and the page and its files. */
        fun isReference(path: String): Boolean = path.startsWith("/openapi/") || path.equals("/scalar", true) || path.startsWith("/scalar/", true)
    }
}
