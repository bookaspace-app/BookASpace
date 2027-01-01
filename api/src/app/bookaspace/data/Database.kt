package app.bookaspace.data

import app.bookaspace.config.DatabaseSettings
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.measure
import app.bookaspace.telemetry.tags
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.instrumentation.jdbc.datasource.JdbcTelemetry
import java.sql.Connection
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.currentOrNull
import org.jetbrains.exposed.v1.jdbc.transactions.transactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

/**
 * The database: a pool of connections to MySQL or TiDB (Hikari), with [Exposed](https://www.jetbrains.com/help/exposed/) on it. The tables are the objects in
 * table objects (`Bookings`, `Teams`, ...); queries are Exposed's DSL, run in [transaction]:
 *
 * ```
 * val teams = db.transaction { Teams.selectAll().where { Teams.tenantId eq tenantId }.orderBy(Teams.name).map { it.toTeam() } }
 *
 * db.transaction(retry = true) {                                              // a deadlock or a lock wait that ran out is tried again
 *     val facility = Facilities.selectAll().where { Facilities.id eq id }.forUpdate().single()   // a locking read: reads the latest rows, and holds them
 *     Bookings.insert(booking)
 *     outbox.enqueue(tenantId, "telegram.booking", payload)                   // in the same transaction as the change
 * }
 * ```
 *
 * [transaction] runs on the IO dispatcher (JDBC blocks), commits when the block returns and rolls back when it throws or the coroutine is cancelled. Inside another
 * transaction it is a part of it: the same connection, and the outer one decides. Isolation is the server's default, which for TiDB is repeatable read
 * with pessimistic locking: **a plain SELECT in a transaction reads the snapshot from its start; `SELECT ... FOR UPDATE` reads the latest rows and locks them.**
 * Read-modify-write must read with `.forUpdate()`.
 *
 * Exposed retries a transaction on any `SQLException`, so its own retry is turned off (`defaultMaxAttempts = 1`); [retry] is what runs again on a deadlock,
 * a lock wait timeout, "pessimistic lock retry limit reached" or a write conflict only. Each transaction is timed in [BookASpaceMetrics], tagged by whether it
 * committed or failed. With an [OpenTelemetry] each statement is a span as well, with its values taken out of the SQL.
 *
 * A [Database] is made explicitly for an application and closed when it stops: several run side by side in one JVM in the tests.
 */
class Database(
    settings: DatabaseSettings,
    private val metrics: BookASpaceMetrics,
    poolName: String = "bookaspace-db",
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    openTelemetry: OpenTelemetry? = metrics.openTelemetry,
) : AutoCloseable {
    internal val tracer = (openTelemetry ?: OpenTelemetry.noop()).getTracer(BookASpaceMetrics.METER_NAME)
    private val pool: HikariDataSource

    /** Exposed's database, for what needs it directly (`SchemaUtils`, `MigrationUtils`). */
    val exposed: ExposedDatabase

    /** For running a transaction again when the database turned it away. */
    val retry: TransactionRetry = TransactionRetry(metrics, tracer)

    init {
        val config = HikariConfig()
        config.poolName = "$poolName-${poolNumber.incrementAndGet()}"
        config.jdbcUrl = settings.url
        settings.user?.let { config.username = it }
        settings.password?.let { config.password = it }
        config.maximumPoolSize = settings.maxPoolSize
        config.minimumIdle = minOf(2, settings.maxPoolSize)
        config.connectionTimeout = settings.connectionTimeout.toMillis()
        // What the code relies on, whatever the URL says: no time zone conversion is ever asked of the driver (see `JdbcTypes`), and batches are sent as one statement
        config.addDataSourceProperty("connectionTimeZone", "UTC")
        config.addDataSourceProperty("forceConnectionTimeZoneToSession", "true")
        config.addDataSourceProperty("rewriteBatchedStatements", "true")
        config.addDataSourceProperty("characterEncoding", "UTF-8")
        // Connecting is not done until it is needed, so that making the pool can't fail, and what can't connect says so where it is used
        config.initializationFailTimeout = -1
        pool = HikariDataSource(config)
        val source = if (openTelemetry == null) pool else {
            val jdbc = JdbcTelemetry.builder(openTelemetry)
                .setDataSourceInstrumenterEnabled(true) // waiting for the pool
                .setTransactionInstrumenterEnabled(true) // COMMIT and ROLLBACK
                .build()
            TracedDataSource(jdbc.wrap(pool), tracer)
        }
        exposed =
            ExposedDatabase.connect(
                source,
                databaseConfig =
                    DatabaseConfig {
                        defaultMaxAttempts = 1
                        dispatcher = this@Database.dispatcher
                    },
            )
    }

    /**
     * Runs [block] in a transaction on one connection (a [JdbcTransaction]: Exposed's statements run in it), and commits it when [block] returns. If [block]
     * throws, or the coroutine is cancelled, it is rolled back. Inside another transaction of this database it is a part of that.
     *
     * With [retry] a transaction that the database turned away is run again, so [block] has to be the whole of it, from taking the locks, and must not do anything
     * outside the database that can't be done twice. See [TransactionRetry]. It can not be asked of a transaction that is inside another.
     */
    suspend fun <T> transaction(retry: Boolean = false, block: suspend JdbcTransaction.() -> T): T {
        if (inTransaction()) {
            require(!retry) { "A transaction inside another can't be run again by itself: the outer one has to ask for retry." }
            return suspendTransaction(exposed) { block() }
        }

        val run: suspend () -> T = {
            val started = System.nanoTime()
            val span = tracer.spanBuilder("db.transaction").startSpan()
            var outcome = "failed"
            try {
                withContext(dispatcher + span.asContextElement()) {
                    suspendTransaction(exposed) {
                        connection.connection // Exposed makes it on first use without a lock, and coroutines of the transaction may be the first at once
                        block()
                    }
                }.also { outcome = "committed" }
            } finally {
                span.setAttribute("bookaspace.db.transaction.outcome", outcome)
                if (outcome == "failed") span.setStatus(StatusCode.ERROR)
                span.end()
                metrics.transactionDuration.record((System.nanoTime() - started) / 1e9, tags("outcome" to outcome))
            }
        }
        return if (retry) this.retry.run(run) else run()
    }

    /** Whether the code calling is in a transaction of this database. */
    fun inTransaction(): Boolean = exposed.transactionManager.currentOrNull() != null

    /** Runs a trivial statement, to know that the database answers. */
    suspend fun ping() {
        transaction { exec("SELECT 1") { } }
    }

    /** Closes the pool: what is running is let finish, and nothing can be started after. */
    override fun close() {
        TransactionManager.closeAndUnregister(exposed)
        pool.close()
    }

    companion object {
        private val poolNumber = AtomicInteger()
    }
}

// Exposed disables autocommit and Hikari resets the connection on close. Both can make network
// round trips that the JDBC statement and transaction instrumenters don't see.
private class TracedDataSource(private val source: DataSource, private val tracer: Tracer) : DataSource by source {
    override fun getConnection(): Connection = trace(source.connection)

    override fun getConnection(username: String?, password: String?): Connection = trace(source.getConnection(username, password))

    private fun trace(connection: Connection): Connection = object : Connection by connection {
        override fun setAutoCommit(autoCommit: Boolean) =
            tracer.measure("db.connection.set_autocommit") { connection.autoCommit = autoCommit }

        override fun close() =
            tracer.measure("db.connection.release") { connection.close() }
    }
}
