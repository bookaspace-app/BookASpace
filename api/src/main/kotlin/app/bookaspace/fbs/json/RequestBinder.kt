@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package app.bookaspace.fbs.json

import app.bookaspace.fbs.data.IntEnum
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Something in a request that could not be bound to the request's class: the name of the property, and why, in the C# API's words. */
class BindingError(val name: String, val reason: String)

/** An enum number that is not one of its members, which the C# kept in the property and the validator (`IsInEnum`) refused. See `Rules.isInEnum`. */
class OutOfRangeEnum(val name: String, val value: String)

class BoundBody(val element: JsonObject?, val errors: List<BindingError>, val outOfRange: List<OutOfRangeEnum>)

/**
 * Turns what a request carries into something a request class can be decoded from, and says what is wrong with it the way FastEndpoints (and
 * System.Text.Json under it) did, as the web app and the tests read those messages.
 *
 * - Property names match in any case, and what the class doesn't have is ignored.
 * - A string where a number is expected is read if it is one; a number or a bool where a string is expected is refused.
 * - A `null` for a property that can't be null leaves it as it is in the class (the C# set it to null, which broke on first use).
 * - Enums are read by name (any case) or by number, as `JsonStringEnumConverter` does.
 */
object RequestBinder {
    /** Binds the body of a request. [body] is null for an empty one, which is an error in its own words. */
    fun bindBody(descriptor: SerialDescriptor, body: ByteArray): BoundBody {
        val parsed = StjParser.parse(body)
        val walker = Walker(parsed, descriptor)
        val failure = try {
            val root = parsed.root
            if (root == null || root is JNull) {
                if (parsed.error != null) null else return BoundBody(JsonObject(emptyMap()), emptyList(), emptyList())
            } else {
                val element = walker.walk(descriptor, root, "")
                if (parsed.error == null) return BoundBody(element as? JsonObject ?: JsonObject(emptyMap()), emptyList(), walker.outOfRange)
                null
            }
        } catch (e: BindFailure) {
            e
        }

        val syntax = parsed.error
        if (failure != null && (syntax == null || failure.offset <= syntax.offset)) {
            return BoundBody(null, listOf(BindingError(failure.path.ifEmpty { SERIALIZER_ERRORS }, failure.reason)), emptyList())
        }
        syntax!!
        val reason = "${syntax.reason} ${parsed.position(syntax.offset)}"
        return BoundBody(null, listOf(BindingError(walker.canonicalPath(syntax.path).ifEmpty { SERIALIZER_ERRORS }, reason)), emptyList())
    }

    /**
     * Binds values that came as text, from the route or the query string, into [into]. The name is matched in any case; a value that is not a value of the
     * property's type is an error, as "Value [x] is not valid for a [Guid] property!". Several values of one name are one, joined with commas.
     */
    fun bindText(descriptor: SerialDescriptor, values: Map<String, List<String>>, into: MutableMap<String, JsonElement>, errors: MutableList<BindingError>) {
        if (descriptor.kind != StructureKind.CLASS) return
        for ((name, texts) in values) {
            val index = elementIndex(descriptor, name)
            if (index < 0) continue
            val element = descriptor.getElementDescriptor(index)
            val canonical = descriptor.getElementName(index)
            val text = texts.joinToString(",")
            val converted = TextConversion.convert(element, text)
            if (converted == null) {
                errors += BindingError(canonical, "Value [$text] is not valid for a [${TextConversion.typeName(element)}] property!")
            } else {
                into[canonical] = converted
            }
        }
    }

    const val SERIALIZER_ERRORS = "serializerErrors"

    internal fun elementIndex(descriptor: SerialDescriptor, name: String): Int {
        var found = -1
        for (i in 0 until descriptor.elementsCount) {
            val candidate = descriptor.getElementName(i)
            if (candidate == name) return i
            if (found < 0 && candidate.equals(name, ignoreCase = true)) found = i
        }
        return found
    }

    /** The C# name of what a descriptor describes, as it is in "could not be converted to Fbs.WebApi.Endpoints.Tenants.Post.Request". */
    fun csName(descriptor: SerialDescriptor): String {
        val name = descriptor.serialName.removeSuffix("?")
        return when {
            name == "kotlin.String" -> "System.String"
            name == "kotlin.Int" -> "System.Int32"
            name == "kotlin.Long" -> "System.Int64"
            name == "kotlin.Short" -> "System.Int16"
            name == "kotlin.Byte" -> "System.Byte"
            name == "kotlin.Boolean" -> "System.Boolean"
            name == "kotlin.Double" -> "System.Double"
            name == "kotlin.Float" -> "System.Single"
            name == "Guid" -> "System.Guid"
            name == "DateTimeOffset" -> "System.DateTimeOffset"
            descriptor.kind == StructureKind.LIST -> "System.Collections.Generic.List`1[${csName(descriptor.getElementDescriptor(0))}]"
            name.startsWith("Fbs.") -> name
            name.startsWith("app.bookaspace.fbs.") -> {
                val parts = name.removePrefix("app.bookaspace.fbs.").split('.')
                "Fbs.WebApi." + (parts.dropLast(1).map { p -> p.replaceFirstChar { it.uppercase() } } + parts.last()).joinToString(".")
            }
            else -> name
        }
    }

    private class BindFailure(val reason: String, val offset: Int, val path: String) : RuntimeException(reason, null, false, false)

    private class Walker(val parsed: ParsedJson, val root: SerialDescriptor) {
        val outOfRange = mutableListOf<OutOfRangeEnum>()

        fun canonicalPath(path: String?): String {
            if (path == null) return ""
            var descriptor: SerialDescriptor? = root
            val out = StringBuilder()
            var i = 0
            while (i < path.length) {
                if (path[i] == '[') {
                    val end = path.indexOf(']', i)
                    out.append(path, i, end + 1)
                    descriptor = descriptor?.takeIf { it.kind == StructureKind.LIST }?.getElementDescriptor(0)
                    i = end + 1
                } else {
                    if (path[i] == '.') i++
                    var end = i
                    while (end < path.length && path[end] != '.' && path[end] != '[') end++
                    val name = path.substring(i, end)
                    val d = descriptor
                    val index = if (d != null && d.kind == StructureKind.CLASS) elementIndex(d, name) else -1
                    if (out.isNotEmpty()) out.append('.')
                    if (index < 0) {
                        // Whatever is inside something the class doesn't have is not described any further
                        out.append(name)
                        return out.toString()
                    }
                    out.append(d!!.getElementName(index))
                    descriptor = d.getElementDescriptor(index)
                    i = end
                }
            }
            return out.toString()
        }

        private fun conversion(descriptor: SerialDescriptor, node: JNode, path: String): BindFailure =
            BindFailure("The JSON value could not be converted to ${csName(descriptor)}. Path: ${"$"}${if (path.isEmpty()) "" else ".$path"} | ${parsed.position(node.firstTokenEnd)}", node.firstTokenEnd, path)

        private fun tokenFailure(node: JNode, path: String, asWhat: String) =
            BindFailure("Cannot get the value of a token type '${node.tokenKind}' as $asWhat.", node.firstTokenEnd, path)

        /** The element for [node], or null to leave the property to its default. */
        fun walk(descriptor: SerialDescriptor, node: JNode, path: String): JsonElement? {
            if (node is JNull) {
                if (descriptor.isNullable) return JsonNull
                // A string, a list or an object that can't be null is left as the class has it. A number, a bool or a Guid is an error, as in the C#.
                return when {
                    descriptor.kind == PrimitiveKind.STRING && descriptor.serialName != "Guid" && descriptor.serialName != "DateTimeOffset" -> null
                    descriptor.kind == StructureKind.LIST || descriptor.kind == StructureKind.CLASS || descriptor.kind == StructureKind.MAP -> null
                    descriptor.kind == PrimitiveKind.BOOLEAN -> throw tokenFailure(node, path, "a boolean")
                    descriptor.kind is PrimitiveKind && descriptor.kind != PrimitiveKind.STRING -> throw tokenFailure(node, path, "a number")
                    descriptor.kind == SerialKind.ENUM -> throw conversion(descriptor, node, path)
                    else -> throw tokenFailure(node, path, "a string")
                }
            }
            return when (val kind = descriptor.kind) {
                StructureKind.CLASS -> walkClass(descriptor, node, path)
                StructureKind.LIST -> walkList(descriptor, node, path)
                StructureKind.MAP, StructureKind.OBJECT, is SerialKind.CONTEXTUAL, is kotlinx.serialization.descriptors.PolymorphicKind -> plain(node)
                SerialKind.ENUM -> walkEnum(descriptor, node, path)
                PrimitiveKind.STRING -> walkString(descriptor, node, path)
                PrimitiveKind.BOOLEAN -> when {
                    node is JBool -> JsonPrimitive(node.value)
                    else -> throw tokenFailure(node, path, "a boolean")
                }
                PrimitiveKind.INT, PrimitiveKind.LONG, PrimitiveKind.SHORT, PrimitiveKind.BYTE -> walkInteger(kind, node, path)
                PrimitiveKind.DOUBLE, PrimitiveKind.FLOAT -> walkFloating(kind, node, path)
                else -> plain(node)
            }
        }

        private fun walkClass(descriptor: SerialDescriptor, node: JNode, path: String): JsonElement {
            if (node !is JObject) throw conversion(descriptor, node, path)
            val out = LinkedHashMap<String, JsonElement>()
            for ((name, child) in node.properties) {
                val index = elementIndex(descriptor, name)
                if (index < 0) continue
                val canonical = descriptor.getElementName(index)
                val element = walk(descriptor.getElementDescriptor(index), child, if (path.isEmpty()) canonical else "$path.$canonical")
                if (element == null) out.remove(canonical) else out[canonical] = element
            }
            return JsonObject(out)
        }

        private fun walkList(descriptor: SerialDescriptor, node: JNode, path: String): JsonElement {
            if (node !is JArray) throw conversion(descriptor, node, path)
            val item = descriptor.getElementDescriptor(0)
            val out = ArrayList<JsonElement>(node.items.size)
            node.items.forEachIndexed { i, child -> out += walk(item, child, "$path[$i]") ?: JsonNull }
            return JsonArray(out)
        }

        private fun walkString(descriptor: SerialDescriptor, node: JNode, path: String): JsonElement {
            if (node !is JString) throw tokenFailure(node, path, "a string")
            when (descriptor.serialName.removeSuffix("?")) {
                "Guid" -> if (Guids.parse(node.value) == null) throw BindFailure("The JSON value is not in a supported Guid format.", node.firstTokenEnd, path)
                "DateTimeOffset" -> if (DateTimeOffsets.parse(node.value) == null) {
                    throw BindFailure("The JSON value is not in a supported DateTimeOffset format.", node.firstTokenEnd, path)
                }
            }
            return JsonPrimitive(node.value)
        }

        private fun walkInteger(kind: SerialKind, node: JNode, path: String): JsonElement {
            val bits = when (kind) {
                PrimitiveKind.LONG -> "Int64"
                PrimitiveKind.SHORT -> "Int16"
                PrimitiveKind.BYTE -> "Byte"
                else -> "Int32"
            }
            val bad = BindFailure("Either the JSON value is not in a supported format, or is out of bounds for an $bits.", node.firstTokenEnd, path)
            val text = when (node) {
                is JNumber -> node.text
                is JString -> node.value
                else -> throw tokenFailure(node, path, "a number")
            }
            val value = text.toLongOrNull() ?: throw bad
            val range = when (kind) {
                PrimitiveKind.LONG -> Long.MIN_VALUE..Long.MAX_VALUE
                PrimitiveKind.SHORT -> Short.MIN_VALUE.toLong()..Short.MAX_VALUE.toLong()
                PrimitiveKind.BYTE -> 0L..255L
                else -> Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
            }
            if (value !in range) throw bad
            return JsonPrimitive(value)
        }

        private fun walkFloating(kind: SerialKind, node: JNode, path: String): JsonElement {
            val text = when (node) {
                is JNumber -> node.text
                is JString -> node.value
                else -> throw tokenFailure(node, path, "a number")
            }
            val value = text.toDoubleOrNull()
                ?: throw BindFailure("Either the JSON value is not in a supported format, or is out of bounds for a ${if (kind == PrimitiveKind.FLOAT) "Single" else "Double"}.", node.firstTokenEnd, path)
            return JsonPrimitive(value)
        }

        private fun walkEnum(descriptor: SerialDescriptor, node: JNode, path: String): JsonElement {
            val info = EnumInfo.of(descriptor)
            when (node) {
                is JString -> {
                    info.byName(node.value)?.let { return JsonPrimitive(it) }
                    node.value.toLongOrNull()?.let { number -> return byNumber(info, number, node, path) }
                }
                is JNumber -> node.text.toLongOrNull()?.let { number -> return byNumber(info, number, node, path) }
                else -> {}
            }
            throw conversion(descriptor, node, path)
        }

        private fun byNumber(info: EnumInfo, number: Long, node: JNode, path: String): JsonElement {
            info.byNumber(number)?.let { return JsonPrimitive(it) }
            // The C# kept the number in the property. A class can't, so it is left at its default and reported where `isInEnum` is asked
            outOfRange += OutOfRangeEnum(path.substringAfterLast('.'), number.toString())
            return JsonNull
        }

        private fun plain(node: JNode): JsonElement = when (node) {
            is JObject -> JsonObject(node.properties.associate { it.first to plain(it.second) })
            is JArray -> JsonArray(node.items.map { plain(it) })
            is JString -> JsonPrimitive(node.value)
            is JNumber -> JsonPrimitive(node.text.toLongOrNull() ?: node.text.toDouble())
            is JBool -> JsonPrimitive(node.value)
            is JNull -> JsonNull
        }
    }
}

/** The members of an enum for reading it by name or number, found from its descriptor. */
internal class EnumInfo private constructor(private val names: List<String>, private val values: List<Long>) {
    fun byName(text: String): String? = names.firstOrNull { it == text } ?: names.firstOrNull { it.equals(text, ignoreCase = true) }

    fun byNumber(number: Long): String? = values.indexOf(number).takeIf { it >= 0 }?.let { names[it] }

    companion object {
        private val cache = java.util.concurrent.ConcurrentHashMap<String, EnumInfo>()

        fun of(descriptor: SerialDescriptor): EnumInfo = cache.getOrPut(descriptor.serialName) {
            val names = (0 until descriptor.elementsCount).map { descriptor.getElementName(it) }
            val constants = try {
                Class.forName(descriptor.serialName.removeSuffix("?")).enumConstants
            } catch (_: ClassNotFoundException) {
                null
            }
            val values = names.indices.map { i ->
                when (val constant = constants?.getOrNull(i)) {
                    is IntEnum -> constant.value.toLong()
                    else -> i.toLong()
                }
            }
            EnumInfo(names, values)
        }
    }
}

/** Reads a value of the route or the query string as the type of a property. */
internal object TextConversion {
    fun typeName(descriptor: SerialDescriptor): String =
        when (descriptor.serialName.removeSuffix("?")) {
            "kotlin.Int" -> "Int32"
            "kotlin.Long" -> "Int64"
            "kotlin.Short" -> "Int16"
            "kotlin.Byte" -> "Byte"
            "kotlin.Boolean" -> "Boolean"
            "kotlin.Double" -> "Double"
            "kotlin.Float" -> "Single"
            "Guid" -> "Guid"
            "DateTimeOffset" -> "DateTimeOffset"
            "kotlin.String" -> "String"
            else -> descriptor.serialName.removeSuffix("?").substringAfterLast('.')
        }

    /** The value as JSON, or null if it can't be one. An empty value is null for something that can be, and a failure for anything else but a string. */
    fun convert(descriptor: SerialDescriptor, text: String): JsonElement? {
        if (text.isEmpty() && descriptor.isNullable) return JsonNull
        return when (descriptor.kind) {
            PrimitiveKind.STRING -> when (descriptor.serialName.removeSuffix("?")) {
                "Guid" -> Guids.parse(text)?.let { JsonPrimitive(it.toString()) }
                "DateTimeOffset" -> DateTimeOffsets.parseLenient(text)?.let { JsonPrimitive(DateTimeOffsets.format(it)) }
                else -> JsonPrimitive(text)
            }
            PrimitiveKind.BOOLEAN -> when {
                text.equals("true", ignoreCase = true) -> JsonPrimitive(true)
                text.equals("false", ignoreCase = true) -> JsonPrimitive(false)
                else -> null
            }
            PrimitiveKind.INT, PrimitiveKind.SHORT, PrimitiveKind.BYTE -> text.trim().toIntOrNull()?.let { JsonPrimitive(it) }
            PrimitiveKind.LONG -> text.trim().toLongOrNull()?.let { JsonPrimitive(it) }
            PrimitiveKind.DOUBLE, PrimitiveKind.FLOAT -> text.trim().toDoubleOrNull()?.let { JsonPrimitive(it) }
            SerialKind.ENUM -> {
                val info = EnumInfo.of(descriptor)
                (info.byName(text) ?: text.toLongOrNull()?.let { info.byNumber(it) })?.let { JsonPrimitive(it) }
            }
            else -> null
        }
    }
}
