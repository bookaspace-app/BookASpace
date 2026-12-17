package app.bookaspace.testing

import app.bookaspace.config.ConnectionString
import app.bookaspace.data.Database
import app.bookaspace.data.Schema
import app.bookaspace.telemetry.BookASpaceMetrics
import java.sql.DriverManager
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName

/**
 * A database of its own for a test run, on a TiDB server that is either given or started in a container that is removed
 * when the tests end. Docker is all it needs.
 *
 * - If `BOOKASPACE_TEST_DB_SERVER` is set it is the server, as an ADO.NET connection string without a database, such as
 *   `Server=127.0.0.1;Port=4000;User ID=root`. Nothing is started or stopped.
 * - Otherwise `pingcap/tidb:v8.5.8` is started with Testcontainers, once for the JVM, and is ready when `:10080/status` answers.
 *
 * Tests run against TiDB rather than MySQL, as that is what production uses and the two differ in how transactions read
 * (see docs/adr/spikes/s3-tidb-concurrency).
 *
 * ```
 * val shared = TestDatabase.shared()                 // the schema is applied; made once, dropped at the end of the run
 * val db = shared.connect()                          // a Database on it, closed when the database is dropped
 *
 * TestDatabase.create().use { empty -> ... }         // an empty one of its own, dropped when closed
 * ```
 *
 * The databases made here are all dropped when the test run ends ([TestDatabaseSessionListener]), including those
 * that were not closed, and the container is stopped.
 */
class TestDatabase private constructor(
    private val server: ConnectionString,
    val name: String,
) : AutoCloseable {
    /** The connection string of the database made for this run, to give to what connects to it. */
    val connectionString: ConnectionString = server.withDatabase(name)

    private val opened = mutableListOf<Database>()
    private var dropped = false

    /**
     * A [Database] on it. It is closed when this is, so it need not be, and one that is closed sooner is left alone. Give it the
     * [metrics] of the application it is for, if what it counts is to be read.
     */
    fun connect(metrics: BookASpaceMetrics = BookASpaceMetrics.noop()): Database {
        val db = Database(connectionString, metrics, poolName = "test-$name")
        synchronized(opened) { opened += db }
        return db
    }

    /** Runs the migrations, if that was not asked for when this was made: the same ones the migrator runs. */
    fun applySchema() {
        Schema.migrate(connectionString)
    }

    /** Drops the database, and closes the pools that were opened on it. */
    fun drop() {
        synchronized(opened) {
            if (dropped) return
            dropped = true
            opened.forEach { quietly { it.close() } }
            opened.clear()
        }
        executeOnServer(server, Schema.dropDatabaseSql(name))
        synchronized(registry) { registry.remove(this) }
    }

    override fun close() = drop()

    override fun toString(): String = "TestDatabase($name)"

    companion object {
        private const val SERVER_VARIABLE = "BOOKASPACE_TEST_DB_SERVER"
        private const val IMAGE = "pingcap/tidb:v8.5.8"

        private val registry = mutableSetOf<TestDatabase>()
        private val lock = Any()
        private var container: GenericContainer<*>? = null
        private var serverString: ConnectionString? = null
        private var sharedDatabase: TestDatabase? = null
        private val sharedLock = Mutex()

        /**
         * The TiDB server, without a database, as a connection string. It is started the first time it is asked for. Starting
         * sometimes fails before anything has run, so it is tried again a couple of times rather than failing every test that needs it.
         */
        fun server(): ConnectionString =
            synchronized(lock) {
                serverString ?: start().also { serverString = it }
            }

        private fun start(): ConnectionString {
            System.getenv(SERVER_VARIABLE)?.takeIf { it.isNotBlank() }?.let { return ConnectionString.parse(it).withDatabase(null) }

            var failure: Throwable? = null
            for (attempt in 1..3) {
                try {
                    val tidb =
                        GenericContainer(DockerImageName.parse(IMAGE))
                            .withExposedPorts(4000, 10080)
                            .waitingFor(Wait.forHttp("/status").forPort(10080).forStatusCode(200))
                    tidb.start()
                    container = tidb
                    return ConnectionString(server = tidb.host, port = tidb.getMappedPort(4000), user = "root")
                } catch (e: Throwable) {
                    failure = e
                    Thread.sleep(2000)
                }
            }
            throw IllegalStateException("Could not start $IMAGE: $failure. Set $SERVER_VARIABLE to use a TiDB that is already running.", failure)
        }

        /**
         * A database with the schema applied, shared by every test that asks for it, as making one for each would take
         * longer than the tests do. Tests keep out of each other's way by having tenants of their own in it. It is made once for
         * the JVM, and dropped when the run ends.
         */
        suspend fun shared(): TestDatabase =
            sharedLock.withLock { sharedDatabase ?: create(withSchema = true).also { sharedDatabase = it } }

        /** Creates a database with a unique name, empty, or with the schema applied. */
        suspend fun create(withSchema: Boolean = false): TestDatabase =
            withContext(Dispatchers.IO) {
                val server = server()
                val database = TestDatabase(server, "bookaspace_test_${UUID.randomUUID().toString().replace("-", "")}")
                executeOnServer(server, Schema.createDatabaseSql(database.name))
                synchronized(registry) { registry += database }
                if (withSchema) database.applySchema()
                database
            }

        /** Drops every database that was made, and stops the container, if it was started. Called when the test run ends. */
        fun shutdown() {
            val all = synchronized(registry) { registry.toList() }
            all.forEach { quietly { it.drop() } }
            synchronized(lock) {
                sharedDatabase = null
                container?.let { quietly { it.stop() } }
                container = null
                serverString = null
            }
        }

        private inline fun quietly(action: () -> Unit) {
            try {
                action()
            } catch (_: Exception) {
                // Cleaning up at the end of a run: what can't be done is left to the server
            }
        }

        private fun executeOnServer(server: ConnectionString, sql: String) {
            DriverManager.getConnection(server.jdbcUrl, server.user, server.password).use { connection ->
                connection.createStatement().use { it.execute(sql) }
            }
        }
    }
}
