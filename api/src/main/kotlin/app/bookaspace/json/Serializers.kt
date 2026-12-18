package app.bookaspace.json

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * A UUID written as lower case with hyphens. Read with or without hyphens.
 *
 * Use it in a file of DTOs with `@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)`.
 */
object UuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Guid", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): UUID = Guids.parse(decoder.decodeString()) ?: throw IllegalArgumentException("The JSON value is not in a supported Guid format.")
}

object Guids {
    private val hyphenated = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val plain = Regex("^([0-9a-fA-F]{8})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{12})$")

    /** A UUID with or without hyphens, and in braces or parentheses, or null. */
    fun parse(text: String): UUID? {
        val t = text.trim().removeSurrounding("{", "}").removeSurrounding("(", ")")
        return when {
            hyphenated.matches(t) -> UUID.fromString(t)
            else -> plain.matchEntire(t)?.let { UUID.fromString(it.destructured.toList().joinToString("-")) }
        }
    }
}

/**
 * A time written as ISO 8601 with its offset, `2026-01-02T03:04:05+00:00`, with a fraction only when there is one, as many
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
    /** `2026-01-02T03:04:05+00:00`, with the fraction written without trailing zeros, at most 7 digits. */
    private val writer: DateTimeFormatter = DateTimeFormatterBuilder()
        .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
        .appendFraction(ChronoField.NANO_OF_SECOND, 0, 7, true)
        .appendOffset("+HH:MM", "+00:00")
        .toFormatter(Locale.ROOT)

    /** A date, or a date and time with an optional fraction and an optional `Z` or offset. */
    private val reader: DateTimeFormatter = DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern("uuuu-MM-dd")
        .optionalStart()
        .appendLiteral('T')
        .appendPattern("HH:mm")
        .optionalStart()
        .appendPattern(":ss")
        .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
        .optionalEnd()
        .optionalStart()
        .appendOffset("+HH:MM", "Z")
        .optionalEnd()
        .optionalEnd()
        .toFormatter(Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)

    fun format(time: OffsetDateTime): String = writer.format(time)

    /** Without an offset it is taken as UTC. */
    fun parse(text: String): OffsetDateTime? =
        try {
            when (val parsed = reader.parseBest(text, OffsetDateTime::from, LocalDateTime::from, LocalDate::from)) {
                is OffsetDateTime -> parsed
                is LocalDateTime -> parsed.atOffset(ZoneOffset.UTC)
                else -> (parsed as LocalDate).atStartOfDay().atOffset(ZoneOffset.UTC)
            }
        } catch (_: DateTimeException) {
            null
        }
}
