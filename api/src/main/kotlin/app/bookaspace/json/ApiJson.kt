package app.bookaspace.json

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.serializer

/**
 * The JSON the API speaks:
 *
 * - names in camelCase (a Kotlin property is already), nulls written, enums by their member name;
 * - IDs and times as [UuidSerializer], [InstantSerializer] and [OffsetDateTimeSerializer] write them;
 * - text escaped with the relaxed rules of .NET's encoder (see [escape]), which is what the web app's tests and clients were written against.
 *
 * ```
 * @file:UseSerializers(UuidSerializer::class, InstantSerializer::class)
 * @Serializable data class UnitResponse(val id: UUID, val name: String)
 * ApiJson.encode(UnitResponse(id, "Alpha"))      // {"id":"…","name":"Alpha"}
 * ```
 */
object ApiJson {
    /** Writes what the API sends. */
    val writer: Json = Json {
        encodeDefaults = true
        explicitNulls = true
    }

    /** Reads what is bound to a request class (the request binder has already dealt with names, kinds and case). */
    val reader: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    inline fun <reified T> encode(value: T): String = encode(serializer<T>(), value)

    fun <T> encode(serializer: KSerializer<T>, value: T): String = escape(writer.encodeToString(serializer, value))

    fun encode(element: JsonElement): String = escape(writer.encodeToString(JsonElement.serializer(), element))

    /**
     * Relaxed escaping on top of what kotlinx writes: a control character, the DEL and C1 controls, line and paragraph
     * separators, and everything outside the Basic Multilingual Plane (as two surrogates) as `\uXXXX` with upper case hex. What is
     * ordinary text (letters of any script, `<`, `&`, `'`, `+`) is left as it is.
     */
    fun escape(json: String): String {
        val sb = StringBuilder(json.length + 16)
        var i = 0
        while (i < json.length) {
            val c = json[i]
            if (c == '\\' && i + 1 < json.length) {
                if (json[i + 1] == 'u' && i + 6 <= json.length) {
                    // kotlinx writes a control character as \u001f
                    sb.append("\\u").append(json.substring(i + 2, i + 6).uppercase())
                    i += 6
                } else {
                    sb.append(c).append(json[i + 1])
                    i += 2
                }
                continue
            }
            if (needsEscape(c)) sb.append("\\u").append("%04X".format(c.code)) else sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun needsEscape(c: Char): Boolean {
        if (c.code < 0x7F) return false
        if (c.isSurrogate()) return true
        return when (Character.getType(c).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.UNASSIGNED, Character.PRIVATE_USE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
            else -> false
        }
    }
}

/**
 * The JSON of what the outbox stores: property names in PascalCase, enums by name. Messages that are waiting in an existing database were written
 * that way, so a payload class has PascalCase properties and is read and written with this.
 */
@OptIn(ExperimentalSerializationApi::class)
object Payloads {
    val json: Json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
        namingStrategy = JsonNamingStrategy { _, _, serialName -> serialName.replaceFirstChar { it.uppercase() } }
    }

    inline fun <reified T> encode(value: T): String = encode(serializer<T>(), value)

    fun <T> encode(serializer: KSerializer<T>, value: T): String = ApiJson.escape(json.encodeToString(serializer, value))

    inline fun <reified T> decode(text: String): T = decode(serializer<T>(), text)

    fun <T> decode(serializer: KSerializer<T>, text: String): T = json.decodeFromString(serializer, text)
}
