package app.bookaspace.config

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * A database connection string in the form ADO.NET and MySqlConnector read, which is what `ConnectionStrings:db` stays
 * in: `Server=host;Port=4000;User ID=root;Password=secret;Database=bookaspace;SslMode=VerifyFull`. It turns into a JDBC URL for
 * MySQL Connector/J, with a user and a password for it to be given separately.
 *
 * Keys are matched without regard to case or spaces, and the names MySqlConnector has for each are accepted:
 * `Server`/`Host`/`Data Source`/`Address`, `Port`, `Database`/`Initial Catalog`, `User ID`/`UserID`/`Uid`/`User`/`Username`,
 * `Password`/`Pwd`, `SslMode`, `Maximum Pool Size`/`MaxPoolSize`, `Connection Timeout`. Any other key is kept in
 * [others] and not used. The values may be in single or double quotes.
 *
 * It does not print its password: [toString] hides it, and [toAdoNetString] is the way to get the real text.
 */
class ConnectionString(
    /** The host, or hosts separated by commas. */
    val server: String,
    val port: Int = DEFAULT_PORT,
    val user: String? = null,
    val password: String? = null,
    /** The database, or null for the server without one, as the migrator and the tests need it to create one. */
    val database: String? = null,
    val sslMode: SslMode = SslMode.Preferred,
    /** The most connections in the pool, if the string says. */
    val maxPoolSize: Int? = null,
    /** How long to wait for a connection, in seconds, if the string says. */
    val connectionTimeoutSeconds: Int? = null,
    /** Keys that are not used, by their names as written. */
    val others: Map<String, String> = emptyMap(),
) {
    /** The values of `SslMode`, and what Connector/J calls each. */
    enum class SslMode(val jdbc: String) {
        None("DISABLED"),
        Preferred("PREFERRED"),
        Required("REQUIRED"),
        VerifyCA("VERIFY_CA"),
        VerifyFull("VERIFY_IDENTITY"),
    }

    init {
        require(server.isNotBlank()) { "The connection string has no Server." }
    }

    /**
     * What the driver is told about the connection, besides the host and database. No time zone conversion is
     * ever asked of it (see `JdbcTypes`), and batches are sent as one statement where they can be.
     */
    val jdbcUrl: String
        get() {
            val hosts =
                server.split(',').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",") { host ->
                    val bare = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
                    "$bare:$port"
                }
            val name = database?.takeIf { it.isNotEmpty() }?.let { encode(it) } ?: ""
            val properties =
                listOf(
                    "sslMode" to sslMode.jdbc,
                    "connectionTimeZone" to "UTC",
                    "forceConnectionTimeZoneToSession" to "true",
                    "rewriteBatchedStatements" to "true",
                    "characterEncoding" to "UTF-8",
                    "tcpKeepAlive" to "true",
                )
            return "jdbc:mysql://$hosts/$name?" + properties.joinToString("&") { (key, value) -> "$key=$value" }
        }

    /** The same connection to a different database, or to none (null or empty), without the others being parsed again. */
    fun withDatabase(database: String?): ConnectionString = copy(database = database?.takeIf { it.isNotEmpty() })

    fun copy(
        server: String = this.server,
        port: Int = this.port,
        user: String? = this.user,
        password: String? = this.password,
        database: String? = this.database,
        sslMode: SslMode = this.sslMode,
        maxPoolSize: Int? = this.maxPoolSize,
        connectionTimeoutSeconds: Int? = this.connectionTimeoutSeconds,
        others: Map<String, String> = this.others,
    ): ConnectionString = ConnectionString(server, port, user, password, database, sslMode, maxPoolSize, connectionTimeoutSeconds, others)

    /** The text again in ADO.NET form, with the password in it. */
    fun toAdoNetString(): String =
        buildList {
                add("Server" to server)
                add("Port" to port.toString())
                user?.let { add("User ID" to it) }
                password?.let { add("Password" to it) }
                database?.let { add("Database" to it) }
                add("SslMode" to sslMode.name)
                maxPoolSize?.let { add("Maximum Pool Size" to it.toString()) }
                connectionTimeoutSeconds?.let { add("Connection Timeout" to it.toString()) }
                others.forEach { (key, value) -> add(key to value) }
            }
            .joinToString(";") { (key, value) -> "$key=${quote(value)}" }

    override fun toString(): String =
        "ConnectionString(server=$server, port=$port, user=$user, password=${if (password == null) "null" else "***"}, database=$database, sslMode=$sslMode)"

    override fun equals(other: Any?): Boolean = other is ConnectionString && toAdoNetString() == other.toAdoNetString()

    override fun hashCode(): Int = toAdoNetString().hashCode()

    companion object {
        const val DEFAULT_PORT = 3306

        private val servers = setOf("server", "host", "datasource", "address", "addr", "networkaddress")
        private val users = setOf("userid", "uid", "user", "username")
        private val passwords = setOf("password", "pwd")
        private val databases = setOf("database", "initialcatalog")

        private fun encode(name: String): String = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20")

        private fun quote(value: String): String =
            when {
                value.none { it == ';' || it == '"' || it == '\'' || it == '=' } && value == value.trim() -> value
                !value.contains('"') -> "\"$value\""
                else -> "'${value.replace("'", "''")}'"
            }

        /** @throws IllegalArgumentException if there is no `Server`, or a value is not one that is allowed. */
        fun parse(text: String): ConnectionString {
            val pairs = split(text)
            var server: String? = null
            var port = DEFAULT_PORT
            var user: String? = null
            var password: String? = null
            var database: String? = null
            var sslMode = SslMode.Preferred
            var maxPoolSize: Int? = null
            var timeout: Int? = null
            val others = LinkedHashMap<String, String>()

            for ((name, value) in pairs) {
                val key = name.replace(" ", "").replace("_", "").lowercase()
                when {
                    key in servers -> server = value
                    key == "port" -> port = value.toIntOrNull() ?: throw IllegalArgumentException("Port is not a number: '$value'")
                    key in users -> user = value
                    key in passwords -> password = value
                    key in databases -> database = value
                    key == "sslmode" ->
                        sslMode =
                            SslMode.entries.firstOrNull { it.name.equals(value.replace(" ", ""), ignoreCase = true) }
                                ?: throw IllegalArgumentException("SslMode '$value' is not one of ${SslMode.entries.joinToString { it.name }}")
                    key == "maximumpoolsize" || key == "maxpoolsize" ->
                        maxPoolSize = value.toIntOrNull() ?: throw IllegalArgumentException("Maximum Pool Size is not a number: '$value'")
                    key == "connectiontimeout" || key == "connecttimeout" ->
                        timeout = value.toIntOrNull() ?: throw IllegalArgumentException("Connection Timeout is not a number: '$value'")
                    else -> others[name] = value
                }
            }

            return ConnectionString(
                server ?: throw IllegalArgumentException("The connection string has no Server."),
                port,
                user,
                password,
                database?.takeIf { it.isNotEmpty() },
                sslMode,
                maxPoolSize,
                timeout,
                others,
            )
        }

        /** `key=value` pairs separated by `;`, where a value in quotes can have a `;` in it, and a doubled quote is one. */
        private fun split(text: String): List<Pair<String, String>> {
            val result = mutableListOf<Pair<String, String>>()
            var i = 0
            while (i < text.length) {
                val equals = text.indexOf('=', i)
                val semicolon = text.indexOf(';', i)
                if (semicolon in 0 until (if (equals < 0) Int.MAX_VALUE else equals)) {
                    // Only a key with no value, such as an empty piece after a trailing ;
                    require(text.substring(i, semicolon).isBlank()) { "The connection string has a key without a value: '${text.substring(i, semicolon).trim()}'" }
                    i = semicolon + 1
                    continue
                }
                if (equals < 0) {
                    require(text.substring(i).isBlank()) { "The connection string has a key without a value: '${text.substring(i).trim()}'" }
                    break
                }

                val key = text.substring(i, equals).trim()
                require(key.isNotEmpty()) { "The connection string has a value with no key." }
                i = equals + 1
                while (i < text.length && text[i] == ' ') i++

                val value = StringBuilder()
                if (i < text.length && (text[i] == '"' || text[i] == '\'')) {
                    val quote = text[i++]
                    var closed = false
                    while (i < text.length) {
                        val c = text[i++]
                        if (c == quote) {
                            if (i < text.length && text[i] == quote) {
                                value.append(quote)
                                i++
                            } else {
                                closed = true
                                break
                            }
                        } else {
                            value.append(c)
                        }
                    }
                    require(closed) { "The connection string has a quote that is not closed." }
                    while (i < text.length && text[i] != ';') {
                        require(text[i] == ' ') { "The connection string has something after a quoted value." }
                        i++
                    }
                    i++
                    result += key to value.toString()
                } else {
                    val end = text.indexOf(';', i).let { if (it < 0) text.length else it }
                    result += key to text.substring(i, end).trim()
                    i = end + 1
                }
            }

            return result
        }
    }
}
