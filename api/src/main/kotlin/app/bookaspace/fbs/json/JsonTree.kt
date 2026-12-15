package app.bookaspace.fbs.json

/**
 * A parsed request body that remembers where everything was, so that what is wrong with it can be said the way
 * `System.Text.Json` says it, with the line and the position in it. The C# API answered 400 with those messages,
 * and the web app shows some of them, so they are kept.
 */
sealed class JNode {
    /** Byte offset of the first byte of the token. */
    abstract val start: Int

    /** Byte offset just after the token, or just after its first byte for `{` and `[`, which is where `System.Text.Json` reports a value of the wrong kind. */
    abstract val firstTokenEnd: Int
}

class JObject(override val start: Int) : JNode() {
    val properties = mutableListOf<Pair<String, JNode>>()
    override val firstTokenEnd: Int get() = start + 1
}

class JArray(override val start: Int) : JNode() {
    val items = mutableListOf<JNode>()
    override val firstTokenEnd: Int get() = start + 1
}

class JString(override val start: Int, val end: Int, val value: String) : JNode() {
    override val firstTokenEnd: Int get() = end
}

class JNumber(override val start: Int, val end: Int, val text: String) : JNode() {
    override val firstTokenEnd: Int get() = end
}

class JBool(override val start: Int, val end: Int, val value: Boolean) : JNode() {
    override val firstTokenEnd: Int get() = end
}

class JNull(override val start: Int, val end: Int) : JNode() {
    override val firstTokenEnd: Int get() = end
}

/** What `System.Text.Json` calls the kind of a token, as it names it in "Cannot get the value of a token type 'Number' as a string". */
val JNode.tokenKind: String
    get() = when (this) {
        is JObject -> "StartObject"
        is JArray -> "StartArray"
        is JString -> "String"
        is JNumber -> "Number"
        is JBool -> if (value) "True" else "False"
        is JNull -> "Null"
    }

/**
 * Why the text is not JSON, in the words of `System.Text.Json` (the C# API's), and where: [offset] is the byte offset the reader had
 * reached, [path] what the C# called the path of the value it was in, which names the error in the problem details (null for `$`).
 */
class JsonSyntaxError(val reason: String, val offset: Int, val path: String?)

/** The result of reading a body. A body that is not valid JSON still has [root] as far as it was read. */
class ParsedJson(val root: JNode?, val error: JsonSyntaxError?, private val bytes: ByteArray) {
    /** `LineNumber: 0 | BytePositionInLine: 12.`, as the messages of `System.Text.Json` end (with the full stop). */
    fun position(offset: Int): String {
        var line = 0
        var lineStart = 0
        for (i in 0 until minOf(offset, bytes.size)) {
            if (bytes[i] == '\n'.code.toByte()) {
                line++
                lineStart = i + 1
            }
        }
        return "LineNumber: $line | BytePositionInLine: ${offset - lineStart}."
    }
}

/**
 * Reads JSON the way `System.Text.Json` does in its default mode (no comments, no trailing commas, depth 64), and fails the same way, with the same words.
 */
object StjParser {
    private const val MAX_DEPTH = 64

    fun parse(text: ByteArray): ParsedJson = Reader(text).run()

    private class Stop : RuntimeException(null, null, false, false)

    private class Reader(val b: ByteArray) {
        var i = 0
        var error: JsonSyntaxError? = null
        var root: JNode? = null

        fun run(): ParsedJson {
            try {
                skipWhitespace()
                if (i >= b.size) fail("The input does not contain any JSON tokens. Expected the input to start with a valid JSON token, when isFinalBlock is true.", i, null)
                val node = value(null, 1)
                skipWhitespace()
                if (i < b.size) fail("'${describe(i)}' is invalid after a single JSON value. Expected end of data.", i, null)
                root = node
            } catch (_: Stop) {
                // error is set
            }
            return ParsedJson(root, error, b)
        }

        private fun fail(reason: String, offset: Int, path: String?): Nothing {
            error = JsonSyntaxError(reason, offset, path)
            throw Stop()
        }

        private fun skipWhitespace() {
            while (i < b.size && (b[i] == ' '.code.toByte() || b[i] == '\t'.code.toByte() || b[i] == '\n'.code.toByte() || b[i] == '\r'.code.toByte())) i++
        }

        /** The character at an offset as the messages show it: a character as itself, a control character as 0x09. */
        private fun describe(at: Int): String {
            val c = b[at].toInt() and 0xFF
            if (c < 0x20) return "0x%02X".format(c)
            if (c < 0x80) return c.toChar().toString()
            // The whole code point
            var end = at + 1
            while (end < b.size && (b[end].toInt() and 0xC0) == 0x80) end++
            return String(b, at, end - at, Charsets.UTF_8)
        }

        /** Reads a value that starts at [i]. [path] is where it is, for naming an error. */
        fun value(path: String?, depth: Int): JNode {
            if (i >= b.size) fail(ZERO_DEPTH, i, path)
            val c = b[i].toInt().toChar()
            return when {
                c == '{' -> obj(path, depth)
                c == '[' -> array(path, depth)
                c == '"' -> string(path)
                c == '-' || c in '0'..'9' -> number(path)
                c == 't' -> literal("true", path) { s, e -> JBool(s, e, true) }
                c == 'f' -> literal("false", path) { s, e -> JBool(s, e, false) }
                c == 'n' -> literal("null", path) { s, e -> JNull(s, e) }
                else -> fail("'${describe(i)}' is an invalid start of a value.", i, path)
            }
        }

        private fun obj(path: String?, depth: Int): JNode {
            if (depth > MAX_DEPTH) fail("The maximum configured depth of $MAX_DEPTH has been exceeded. Cannot read next JSON object.", i + 1, path)
            val node = JObject(i)
            if (root == null) root = node
            i++
            skipWhitespace()
            if (i >= b.size) fail(ZERO_DEPTH, i, path)
            if (b[i] == '}'.code.toByte()) {
                i++
                return node
            }
            while (true) {
                if (i >= b.size) fail(ZERO_DEPTH, i, path)
                if (b[i] != '"'.code.toByte()) fail("'${describe(i)}' is an invalid start of a property name. Expected a '\"'.", i, path)
                val name = string(path)
                skipWhitespace()
                if (i >= b.size) fail(ZERO_DEPTH, i, path)
                if (b[i] != ':'.code.toByte()) fail("'${describe(i)}' is invalid after a property name. Expected a ':'.", i, path)
                i++
                skipWhitespace()
                val childPath = (path?.plus(".") ?: "") + name.value
                val child = value(childPath, depth + 1)
                node.properties += name.value to child
                skipWhitespace()
                if (i >= b.size) fail(ZERO_DEPTH, i, path)
                when (b[i].toInt().toChar()) {
                    ',' -> {
                        i++
                        skipWhitespace()
                        if (i < b.size && b[i] == '}'.code.toByte()) {
                            fail("The JSON object contains a trailing comma at the end which is not supported in this mode. Change the reader options.", i, path)
                        }
                    }
                    '}' -> {
                        i++
                        return node
                    }
                    else -> fail("'${describe(i)}' is invalid after a value. Expected either ',', '}', or ']'.", i, path)
                }
            }
        }

        private fun array(path: String?, depth: Int): JNode {
            if (depth > MAX_DEPTH) fail("The maximum configured depth of $MAX_DEPTH has been exceeded. Cannot read next JSON array.", i + 1, path)
            val node = JArray(i)
            if (root == null) root = node
            i++
            skipWhitespace()
            if (i >= b.size) fail(ZERO_DEPTH, i, path)
            if (b[i] == ']'.code.toByte()) {
                i++
                return node
            }
            while (true) {
                skipWhitespace()
                val child = value("${path ?: ""}[${node.items.size}]", depth + 1)
                node.items += child
                skipWhitespace()
                if (i >= b.size) fail(ZERO_DEPTH, i, path)
                when (b[i].toInt().toChar()) {
                    ',' -> {
                        i++
                        skipWhitespace()
                        if (i < b.size && b[i] == ']'.code.toByte()) {
                            fail("The JSON array contains a trailing comma at the end which is not supported in this mode. Change the reader options.", i, path)
                        }
                    }
                    ']' -> {
                        i++
                        return node
                    }
                    else -> fail("'${describe(i)}' is invalid after a value. Expected either ',', '}', or ']'.", i, path)
                }
            }
        }

        private fun string(path: String?): JString {
            val start = i
            i++
            val out = StringBuilder()
            val raw = java.io.ByteArrayOutputStream()
            fun flush() {
                if (raw.size() > 0) {
                    out.append(String(raw.toByteArray(), Charsets.UTF_8))
                    raw.reset()
                }
            }
            while (true) {
                if (i >= b.size) fail("Expected end of string, but instead reached end of data.", i, path)
                val c = b[i].toInt() and 0xFF
                when {
                    c == '"'.code -> {
                        flush()
                        i++
                        return JString(start, i, out.toString())
                    }
                    c < 0x20 -> fail("'${describe(i)}' is invalid within a JSON string. The string should be correctly escaped.", i, path)
                    c == '\\'.code -> {
                        flush()
                        i++
                        if (i >= b.size) fail("Expected end of string, but instead reached end of data.", i, path)
                        when (val e = b[i].toInt().toChar()) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                var code = 0
                                for (k in 1..4) {
                                    val at = i + k
                                    if (at >= b.size) fail("Expected end of string, but instead reached end of data.", b.size, path)
                                    val digit = Character.digit(b[at].toInt().toChar(), 16)
                                    if (digit < 0) fail("'${describe(at)}' is not a hex digit. The string should be correctly escaped.", at, path)
                                    code = code * 16 + digit
                                }
                                out.append(code.toChar())
                                i += 4
                            }
                            else -> fail("'${describe(i)}' is an invalid escapable character within a JSON string. The string should be correctly escaped.", i, path)
                        }
                        i++
                    }
                    else -> {
                        raw.write(c)
                        i++
                    }
                }
            }
        }

        private fun number(path: String?): JNode {
            val start = i
            if (b[i] == '-'.code.toByte()) {
                i++
                if (i >= b.size) fail("Expected a digit ('0'-'9') after a sign character (+ or -), but instead reached end of data.", i, path)
                if (b[i] !in DIGITS) {
                    fail("'${describe(i)}' is invalid within a number, immediately after a sign character ('+' or '-'). Expected a digit ('0'-'9').", i, path)
                }
            }
            if (b[i] == '0'.code.toByte()) {
                i++
                if (i < b.size && b[i] in DIGITS) fail("Invalid leading zero before '${describe(i)}'.", i, path)
            } else {
                while (i < b.size && b[i] in DIGITS) i++
            }
            if (i < b.size && b[i] == '.'.code.toByte()) {
                i++
                if (i >= b.size) fail("Expected a digit ('0'-'9') after the decimal point ('.'), but instead reached end of data.", i, path)
                if (b[i] !in DIGITS) {
                    fail("'${describe(i)}' is invalid within a number, immediately after a decimal point ('.'). Expected a digit ('0'-'9').", i, path)
                }
                while (i < b.size && b[i] in DIGITS) i++
            }
            if (i < b.size && (b[i] == 'e'.code.toByte() || b[i] == 'E'.code.toByte())) {
                i++
                if (i < b.size && (b[i] == '+'.code.toByte() || b[i] == '-'.code.toByte())) i++
                if (i >= b.size) fail("Expected a digit ('0'-'9') after the exponent, but instead reached end of data.", i, path)
                if (b[i] !in DIGITS) {
                    fail("'${describe(i)}' is invalid within a number, immediately after an exponent character ('E' or 'e'). Expected a digit ('0'-'9').", i, path)
                }
                while (i < b.size && b[i] in DIGITS) i++
            }
            if (i < b.size && !isDelimiter(b[i])) fail("'${describe(i)}' is an invalid end of a number. Expected a delimiter.", i, path)
            return JNumber(start, i, String(b, start, i - start, Charsets.US_ASCII))
        }

        private fun isDelimiter(c: Byte): Boolean = c.toInt().toChar() in " \t\r\n,]}"

        private fun literal(word: String, path: String?, make: (Int, Int) -> JNode): JNode {
            val start = i
            var k = 0
            while (k < word.length && i + k < b.size && b[i + k].toInt().toChar() == word[k]) k++
            if (k < word.length) {
                // What was there, up to the next delimiter or the end
                var end = i + k
                while (end < b.size && !isDelimiter(b[end])) end++
                fail("'${String(b, i, end - i, Charsets.UTF_8)}' is an invalid JSON literal. Expected the literal '$word'.", i + k, path)
            }
            i += word.length
            if (i < b.size && !isDelimiter(b[i])) fail("'${describe(i)}' is an invalid end of a JSON literal. Expected a delimiter.", i, path)
            return make(start, i)
        }

        companion object {
            private const val ZERO_DEPTH =
                "Expected depth to be zero at the end of the JSON payload. There is an open JSON object or array that should be closed."
            private val DIGITS = '0'.code.toByte()..'9'.code.toByte()
        }
    }
}
