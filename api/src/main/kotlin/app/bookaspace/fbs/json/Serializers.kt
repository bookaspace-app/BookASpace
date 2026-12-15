package app.bookaspace.fbs.json

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * `Guid` the way System.Text.Json writes it: lower case, with hyphens. Read with or without hyphens. The descriptor is named `Guid` so the request binder
 * can tell it apart from an ordinary string and say what the C# API said for a malformed one.
 *
 * Use it in a file of DTOs with `@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)`.
 */
object UuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Guid", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString().lowercase())

    override fun deserialize(decoder: Decoder): UUID = Guids.parse(decoder.decodeString()) ?: throw IllegalArgumentException("The JSON value is not in a supported Guid format.")
}

object Guids {
    private val hyphenated = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val plain = Regex("^[0-9a-fA-F]{32}$")

    /** A Guid in the forms .NET reads (`D`, `N`, and those two in braces or parentheses), or null. */
    fun parse(text: String): UUID? {
        var t = text.trim()
        if ((t.startsWith("{") && t.endsWith("}")) || (t.startsWith("(") && t.endsWith(")"))) t = t.substring(1, t.length - 1)
        return when {
            hyphenated.matches(t) -> UUID.fromString(t)
            plain.matches(t) -> UUID.fromString("${t.substring(0, 8)}-${t.substring(8, 12)}-${t.substring(12, 16)}-${t.substring(16, 20)}-${t.substring(20)}")
            else -> null
        }
    }
}

/**
 * `DateTimeOffset`, which the C# API wrote as ISO 8601 with its offset, `2026-01-02T03:04:05+00:00`, with a fraction only when there is one, as many
 * digits as it needs up to seven. An [Instant] is written in UTC (`+00:00`). Use [OffsetDateTimeSerializer] where the offset it was sent with is kept.
 */
object InstantSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("DateTimeOffset", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(DateTimeOffsets.format(value.atOffset(ZoneOffset.UTC)))

    override fun deserialize(decoder: Decoder): Instant =
        DateTimeOffsets.parse(decoder.decodeString())?.toInstant() ?: throw IllegalArgumentException("The JSON value is not in a supported DateTimeOffset format.")
}

/** Like [InstantSerializer], and keeps the offset: a time that came in as `+08:00` goes out as `+08:00`. */
object OffsetDateTimeSerializer : KSerializer<OffsetDateTime> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("DateTimeOffset", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: OffsetDateTime) = encoder.encodeString(DateTimeOffsets.format(value))

    override fun deserialize(decoder: Decoder): OffsetDateTime =
        DateTimeOffsets.parse(decoder.decodeString()) ?: throw IllegalArgumentException("The JSON value is not in a supported DateTimeOffset format.")
}

object DateTimeOffsets {
    private val iso = Regex("""^(\d{4})-(\d{2})-(\d{2})(?:[Tt](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,16}))?)?(Z|z|[+-]\d{2}:\d{2})?)?$""")

    /** `2026-01-02T03:04:05+00:00`, with the fraction System.Text.Json writes (no trailing zeros, at most 7 digits). */
    fun format(time: OffsetDateTime): String {
        val sb = StringBuilder()
        val year = time.year
        sb.append("%04d-%02d-%02dT%02d:%02d:%02d".format(year, time.monthValue, time.dayOfMonth, time.hour, time.minute, time.second))
        val ticks = time.nano / 100
        if (ticks != 0) sb.append('.').append("%07d".format(ticks).trimEnd('0'))
        val offsetSeconds = time.offset.totalSeconds
        val sign = if (offsetSeconds < 0) '-' else '+'
        val abs = kotlin.math.abs(offsetSeconds)
        sb.append(sign).append("%02d:%02d".format(abs / 3600, abs / 60 % 60))
        return sb.toString()
    }

    /**
     * The forms System.Text.Json reads: a date, or a date and time with an optional fraction and an optional `Z` or offset. Without an offset it is
     * taken as UTC, which is the time zone of the server (as of the container the C# API ran in).
     */
    fun parse(text: String): OffsetDateTime? {
        val m = iso.matchEntire(text) ?: return null
        return try {
            val date = LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            if (m.groupValues[4].isEmpty()) return date.atStartOfDay().atOffset(ZoneOffset.UTC)
            val fraction = m.groupValues[7]
            val nanos = if (fraction.isEmpty()) 0 else fraction.padEnd(9, '0').substring(0, 9).toInt()
            val time = LocalDateTime.of(date, java.time.LocalTime.of(m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].ifEmpty { "0" }.toInt(), nanos))
            val offset = m.groupValues[8]
            val zone = if (offset.isEmpty() || offset.equals("Z", ignoreCase = true)) ZoneOffset.UTC else ZoneOffset.of(offset)
            time.atOffset(zone)
        } catch (_: java.time.DateTimeException) {
            null
        }
    }

    /**
     * What `DateTimeOffset.TryParse` takes in a query string: the forms above, and a space for the `T`. Anything else it takes is not taken here.
     */
    fun parseLenient(text: String): OffsetDateTime? = parse(text.trim().replace(' ', 'T'))
}
