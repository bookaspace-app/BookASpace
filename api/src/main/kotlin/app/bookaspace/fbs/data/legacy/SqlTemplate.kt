package app.bookaspace.fbs.data.legacy

/**
 * A statement ready to run: SQL with only `?` in it, and the values for them in order.
 *
 * What the caller writes is either positional (`?`, with the values in the same order) or named (`:name`, with a map).
 * A collection given for a `?` or a `:name` becomes a list of them (`Id IN (?)` with three ids is `Id IN (?, ?, ?)`),
 * and an empty collection is an error, because `IN ()` can't be written and `IN (NULL)` quietly matches nothing, which is
 * the opposite of what `NOT IN` would then do. Text in quotes, in backticks and in comments is left as it is, so a
 * `?` or a `:` in a string is not taken for a parameter.
 *
 * A parameter that is not used, or a name that is not given, is an error as well: it is nearly always a typo.
 */
internal class SqlTemplate private constructor(val sql: String, val values: List<Any?>) {
    companion object {
        fun positional(sql: String, args: List<Any?>): SqlTemplate {
            val out = StringBuilder(sql.length + 16)
            val values = ArrayList<Any?>(args.size)
            var used = 0
            scan(sql, out) { c, _, _ ->
                if (c == '?') {
                    if (used >= args.size) {
                        throw IllegalArgumentException("The statement has more ? than the ${args.size} value(s) given: $sql")
                    }
                    expand(args[used++], out, values)
                    true
                } else {
                    false
                }
            }
            require(used == args.size) { "The statement has $used ? but ${args.size} value(s) were given: $sql" }
            return SqlTemplate(out.toString(), values)
        }

        fun named(sql: String, args: Map<String, Any?>): SqlTemplate {
            val out = StringBuilder(sql.length + 16)
            val values = ArrayList<Any?>()
            val used = HashSet<String>()
            scan(sql, out) { c, text, at ->
                when {
                    c == '?' -> throw IllegalArgumentException("A statement with named parameters can't have a ? as well: $sql")
                    c == ':' && at + 1 < text.length && isNameStart(text[at + 1]) && (at == 0 || (text[at - 1] != ':' && !isNamePart(text[at - 1]))) -> {
                        var end = at + 1
                        while (end < text.length && isNamePart(text[end])) end++
                        val name = text.substring(at + 1, end)
                        require(args.containsKey(name)) { "The statement uses :$name, which was not given a value: $sql" }
                        used += name
                        expand(args[name], out, values)
                        // Tell the scanner how much was taken
                        end - at
                    }
                    else -> false
                }
            }
            val unused = args.keys - used
            require(unused.isEmpty()) { "The value(s) given for ${unused.joinToString { ":$it" }} are not used by the statement: $sql" }
            return SqlTemplate(out.toString(), values)
        }

        private fun isNameStart(c: Char) = c.isLetter() || c == '_'

        private fun isNamePart(c: Char) = c.isLetterOrDigit() || c == '_'

        private fun expand(value: Any?, out: StringBuilder, values: MutableList<Any?>) {
            if (value is Collection<*>) {
                require(value.isNotEmpty()) { "An empty list can't be a parameter: there is nothing to match, so the statement should not be run." }
                value.forEachIndexed { i, item ->
                    require(item !is Collection<*>) { "A list can't have a list in it." }
                    if (i > 0) out.append(", ")
                    out.append('?')
                    values += item
                }
            } else {
                out.append('?')
                values += value
            }
        }

        /**
         * Copies [sql] to [out], calling [onSpecial] for each character that is outside of quotes and comments. It
         * returns false if the character is to be copied as it is, true if it has taken the character, or the number
         * of characters it has taken.
         */
        private inline fun scan(sql: String, out: StringBuilder, onSpecial: (Char, String, Int) -> Any) {
            var i = 0
            val n = sql.length
            while (i < n) {
                val c = sql[i]
                when {
                    c == '\'' || c == '"' || c == '`' -> {
                        val start = i++
                        while (i < n) {
                            val d = sql[i]
                            if (d == '\\' && c != '`') {
                                i += 2
                            } else if (d == c) {
                                if (i + 1 < n && sql[i + 1] == c) i += 2 else break
                            } else {
                                i++
                            }
                        }
                        i = minOf(i + 1, n)
                        out.append(sql, start, i)
                    }
                    c == '#' || (c == '-' && i + 2 < n && sql[i + 1] == '-' && sql[i + 2].isWhitespace()) -> {
                        val end = sql.indexOf('\n', i).let { if (it < 0) n else it }
                        out.append(sql, i, end)
                        i = end
                    }
                    c == '/' && i + 1 < n && sql[i + 1] == '*' -> {
                        val end = sql.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                        out.append(sql, i, end)
                        i = end
                    }
                    else ->
                        when (val taken = onSpecial(c, sql, i)) {
                            true -> i++
                            is Int -> i += taken
                            else -> {
                                out.append(c)
                                i++
                            }
                        }
                }
            }
        }
    }
}
