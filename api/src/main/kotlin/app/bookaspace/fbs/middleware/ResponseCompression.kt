package app.bookaspace.fbs.middleware

import com.aayushatharva.brotli4j.Brotli4jLoader
import com.aayushatharva.brotli4j.encoder.Encoder
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.Application
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.application.install
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.matchContentType
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.compression.gzip
import io.ktor.util.ContentEncoder
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.toByteArray
import io.ktor.utils.io.writeFully
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Brotli, which Ktor has no encoder for. The level is the fastest (1), as `CompressionLevel.Fastest` was: what is compressed is answered on the
 * request, so the time it takes matters more than the size. The body is read whole first, as the responses that are compressed (JSON) are made whole.
 */
internal object BrotliEncoder : ContentEncoder {
    override val name: String = "br"

    init {
        Brotli4jLoader.ensureAvailability()
    }

    private fun compress(bytes: ByteArray): ByteArray = Encoder.compress(bytes, Encoder.Parameters().setQuality(1))

    override fun encode(source: ByteReadChannel, coroutineContext: CoroutineContext): ByteReadChannel = launchEncoding(source, coroutineContext)

    private fun launchEncoding(source: ByteReadChannel, coroutineContext: CoroutineContext): ByteReadChannel {
        val result = ByteChannel()
        CoroutineScope(coroutineContext).launch {
            try {
                result.writeFully(compress(source.toByteArray()))
                result.flushAndClose()
            } catch (e: Throwable) {
                result.close(e)
            }
        }

        return result
    }

    override fun encode(source: ByteWriteChannel, coroutineContext: CoroutineContext): ByteWriteChannel {
        val channel = ByteChannel()
        CoroutineScope(coroutineContext).launch {
            try {
                source.writeFully(compress(channel.toByteArray()))
                source.flushAndClose()
            } catch (e: Throwable) {
                source.close(e)
            }
        }

        return channel
    }

    override fun decode(source: ByteReadChannel, coroutineContext: CoroutineContext): ByteReadChannel =
        throw UnsupportedOperationException("Brotli is only used to compress responses.")

}

private val JSON_TYPES = arrayOf(ContentType.Application.Json, ContentType.parse("application/problem+json"))

/**
 * Booking lists grow with every booking and compress well: JSON (`application/json` and `application/problem+json`) is compressed with Brotli or gzip,
 * whichever the client prefers (Brotli if it has no preference; `Accept-Encoding` is read as ASP.NET's response compression did), at the fastest
 * level, whatever its size, and over HTTPS as well.
 */
fun Application.installResponseCompression() {
    // Whether or not it was compressed, what it is depends on what was asked for: caches have to know
    sendPipeline.intercept(ApplicationSendPipeline.After) { content ->
        val type = (content as? OutgoingContent)?.contentType
        if (type != null && JSON_TYPES.any { type.match(it) } && context.response.headers.values(HttpHeaders.Vary).none { it.contains(HttpHeaders.AcceptEncoding, ignoreCase = true) }) {
            context.response.headers.append(HttpHeaders.Vary, HttpHeaders.AcceptEncoding)
        }
    }

    install(Compression) {
        encoder(BrotliEncoder) {
            priority = 1.0
            matchContentType(*JSON_TYPES)
            minimumSize(0)
        }
        gzip {
            priority = 0.9
            matchContentType(*JSON_TYPES)
            minimumSize(0)
        }
    }
}
