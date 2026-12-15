package app.bookaspace.fbs.config

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Configuration the way ASP.NET Core's `IConfiguration` reads it, so that the keys and environment variables of the
 * C# deployment keep working.
 *
 * Every value is text, found by a key of `:`-separated parts, such as `Telegram:Token` or `Clerk:AuthorizedParties:0`.
 * Keys are not case-sensitive. A JSON object makes a part of the key and a JSON array makes parts that are
 * numbers, so `{"Clerk": {"AuthorizedParties": ["a", "b"]}}` has `Clerk:AuthorizedParties:1`.
 *
 * Where a key is in more than one place the last of these wins:
 * 1. `appsettings.json` from the class path (the defaults)
 * 2. `appsettings.{Environment}.json` from the class path, if there is one
 * 3. the same two files in the content root directory, if one is given and they are there
 * 4. environment variables, with `__` for `:`, as in `ConnectionStrings__db`
 * 5. the overrides given to [load], which is what tests use where C# tests call `UseSetting`
 *
 * A [Configuration] does not change once it is made. [section] gives a view of the part of it below a key.
 */
class Configuration private constructor(
    private val entries: Map<String, Entry>,
    /** The path of this view below the root, in the case it was asked for in. Empty for the whole configuration. */
    private val prefix: String,
    /** The environment, such as `Development`: `ASPNETCORE_ENVIRONMENT`, and `Production` if that is not set. */
    val environmentName: String,
) {
    private data class Entry(val key: String, val value: String?)

    val isDevelopment: Boolean get() = environmentName.equals("Development", ignoreCase = true)

    val isProduction: Boolean get() = environmentName.equals("Production", ignoreCase = true)

    private fun fullKey(key: String): String = if (prefix.isEmpty()) key else if (key.isEmpty()) prefix else "$prefix$SEPARATOR$key"

    /** The value of [key], or null if there is none. An empty string is a value. */
    operator fun get(key: String): String? = entries[normalize(fullKey(key))]?.value

    /** As [get], but nothing at all is an error, for what the application cannot start without. */
    fun require(key: String): String =
        get(key) ?: throw IllegalStateException("${fullKey(key)} is required.")

    fun getString(key: String, default: String): String = get(key) ?: default

    fun getInt(key: String): Int? = get(key)?.let { parse(key, "an integer", it) { text -> text.trim().toInt() } }

    fun getInt(key: String, default: Int): Int = getInt(key) ?: default

    fun getLong(key: String): Long? = get(key)?.let { parse(key, "an integer", it) { text -> text.trim().toLong() } }

    fun getLong(key: String, default: Long): Long = getLong(key) ?: default

    fun getDouble(key: String): Double? = get(key)?.let { parse(key, "a number", it) { text -> text.trim().toDouble() } }

    fun getDouble(key: String, default: Double): Double = getDouble(key) ?: default

    /** `true` or `false`, in any case, as .NET reads them. */
    fun getBoolean(key: String): Boolean? =
        get(key)?.let {
            parse(key, "true or false", it) { text ->
                when (text.trim().lowercase()) {
                    "true" -> true
                    "false" -> false
                    else -> throw IllegalArgumentException()
                }
            }
        }

    fun getBoolean(key: String, default: Boolean): Boolean = getBoolean(key) ?: default

    /** A length of time in the form .NET's `TimeSpan` has, such as `00:00:01`, `00:05:00`, `1.12:00:00` or `00:00:00.250`. */
    fun getDuration(key: String): Duration? = get(key)?.let { parse(key, "a time span such as 00:00:01", it, TimeSpans::parse) }

    fun getDuration(key: String, default: Duration): Duration = getDuration(key) ?: default

    /** An enum member by its name, in any case, as .NET reads them. */
    inline fun <reified E : Enum<E>> getEnum(key: String): E? =
        get(key)?.let { text ->
            enumValues<E>().firstOrNull { it.name.equals(text.trim(), ignoreCase = true) }
                ?: throw IllegalStateException("The value of $key is not one of ${enumValues<E>().joinToString { it.name }}: '$text'.")
        }

    /** The view of the keys below [key]: `section("Limits").getInt("MaxUnits")` is `getInt("Limits:MaxUnits")`. */
    fun section(key: String): Configuration = Configuration(entries, fullKey(key), environmentName)

    /** Whether there is a value at [key], or anything below it. */
    fun exists(key: String): Boolean {
        val full = normalize(fullKey(key))
        return entries.containsKey(full) || entries.keys.any { it.startsWith(full + SEPARATOR) }
    }

    /** The names of the keys directly below this one, in the case they were written in: numbers (array indexes) first, in order, then the rest alphabetically, as ASP.NET orders them. */
    fun children(): List<String> {
        val start = if (prefix.isEmpty()) "" else normalize(prefix) + SEPARATOR
        val found = LinkedHashMap<String, String>()
        for ((normalized, entry) in entries) {
            if (!normalized.startsWith(start) || normalized.length == start.length) continue
            val rest = normalized.substring(start.length)
            val length = rest.indexOf(SEPARATOR).let { if (it < 0) rest.length else it }
            // The original case, from the same position in the key as it was written
            val original = entry.key.substring(start.length, start.length + length)
            found.putIfAbsent(rest.substring(0, length), original)
        }

        return found.entries
            .sortedWith(compareBy<Map.Entry<String, String>>({ it.key.toIntOrNull() == null }, { it.key.toIntOrNull() }, { it.key }))
            .map { it.value }
    }

    /**
     * The values of an array: `Clerk:AuthorizedParties:0`, `Clerk:AuthorizedParties:1`, ... in index order, as
     * `Clerk__AuthorizedParties__0` does from the environment. Empty if there is none.
     */
    fun getArray(key: String): List<String> {
        val items = section(key)
        return items.children().mapNotNull { items[it] }
    }

    private inline fun <T> parse(key: String, what: String, text: String, parser: (String) -> T): T =
        try {
            parser(text)
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("The value of ${fullKey(key)} is not $what: '$text'.", e)
        }

    /** What is in it, with keys and values, for looking at when a test goes wrong. Values are not shown, as they can be secrets. */
    override fun toString(): String = "Configuration(environment=$environmentName, keys=${entries.values.map { it.key }.sorted()})"

    companion object {
        const val SEPARATOR = ":"

        private const val APPSETTINGS = "appsettings"
        private val json = Json

        /**
         * Reads the configuration.
         *
         * @param environment the environment variables: pass a map to make the result independent of the process's own.
         * @param overrides what takes the place of everything else, by key. For tests: `mapOf("Limits:MaxUnits" to "1")`.
         * @param environmentName the environment to use, in place of `ASPNETCORE_ENVIRONMENT` (or `DOTNET_ENVIRONMENT`).
         * @param contentRoot a directory that may have `appsettings.json` files of its own, which add to those of the
         * class path. Optional, as it is in ASP.NET.
         * @param classLoader where the `appsettings` resources are found.
         */
        fun load(
            environment: Map<String, String> = System.getenv(),
            overrides: Map<String, String?> = emptyMap(),
            environmentName: String? = null,
            contentRoot: Path? = null,
            classLoader: ClassLoader = Configuration::class.java.classLoader,
        ): Configuration {
            val name =
                environmentName?.takeIf { it.isNotBlank() }
                    ?: environment["ASPNETCORE_ENVIRONMENT"]?.takeIf { it.isNotBlank() }
                    ?: environment["DOTNET_ENVIRONMENT"]?.takeIf { it.isNotBlank() }
                    ?: "Production"

            val flat = LinkedHashMap<String, Entry>()

            fun put(key: String, value: String?) {
                val normalized = normalize(key)
                // A later layer's spelling of the key is the one kept, as the value is
                flat.remove(normalized)
                flat[normalized] = Entry(key, value)
            }

            for (file in listOf("$APPSETTINGS.json", "$APPSETTINGS.$name.json")) {
                classLoader.getResourceAsStream(file)?.use { flattenJson(it.readBytes().decodeToString(), ::put) }
            }

            if (contentRoot != null) {
                for (file in listOf("$APPSETTINGS.json", "$APPSETTINGS.$name.json")) {
                    val path = contentRoot.resolve(file)
                    if (Files.isRegularFile(path)) flattenJson(Files.readString(path), ::put)
                }
            }

            for ((variable, value) in environment) {
                put(variable.replace("__", SEPARATOR), value)
            }

            for ((key, value) in overrides) put(key, value)

            return Configuration(flat, "", name)
        }

        /** An empty configuration of the given environment, with only what is in [values]. */
        fun of(vararg values: Pair<String, String?>, environmentName: String = "Production"): Configuration =
            load(environment = emptyMap(), overrides = values.toMap(), environmentName = environmentName, classLoader = EmptyClassLoader)

        private object EmptyClassLoader : ClassLoader(null)

        private fun normalize(key: String): String = key.lowercase()

        private fun flattenJson(text: String, put: (String, String?) -> Unit) {
            val root = json.parseToJsonElement(text)
            require(root is JsonObject) { "A settings file has to be a JSON object." }
            flatten("", root, put)
        }

        private fun flatten(path: String, element: JsonElement, put: (String, String?) -> Unit) {
            when (element) {
                is JsonObject -> element.forEach { (name, value) -> flatten(if (path.isEmpty()) name else "$path$SEPARATOR$name", value, put) }
                is JsonArray -> element.forEachIndexed { index, value -> flatten("$path$SEPARATOR$index", value, put) }
                is JsonNull -> put(path, null)
                is JsonPrimitive -> put(path, if (element.isString) element.content else element.content.let { primitiveText(it) })
            }
        }

        // .NET writes a JSON boolean as True and False. Reading is not case-sensitive, so the difference is not seen
        private fun primitiveText(content: String): String = if (content == "true") "True" else if (content == "false") "False" else content
    }
}
