package app.bookaspace.data

import app.bookaspace.config.DatabaseSettings
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.tags
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.Key
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.core.statements.StatementInterceptor
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.core.statements.api.PreparedStatementApi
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
 * a lock wait timeout, "pessimistic lock retry limit reached" or a write conflict only. Every statement is timed and counted by kind (`select`, `insert`, ...: never
 * by text) in [BookASpaceMetrics] by [StatementMetrics].
 *
 * A [Database] is made explicitly for an application and closed when it stops: several run side by side in one JVM in the tests.
 */
class Database(
    settings: DatabaseSettings,
    private val metrics: BookASpaceMetrics,
    poolName: String = "bookaspace-db",
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AutoCloseable {
    private val pool: HikariDataSource

    /** Exposed's database, for what needs it directly (`SchemaUtils`, `MigrationUtils`). */
    val exposed: ExposedDatabase

    /** For running a transaction again when the database turned it away. */
    val retry: TransactionRetry = TransactionRetry(metrics)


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
        exposed =
            ExposedDatabase.connect(
                pool,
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
        val outer = currentCoroutineContext()[Scope]?.takeIf { it.owner === this }
        if (outer != null) {
            require(!retry) { "A transaction inside another can't be run again by itself: the outer one has to ask for retry." }
            check(!outer.ended) { "The transaction has ended: what outlives it can't use its connection." }
            return withContext(dispatcher) { block(outer.transaction) }
        }

        val run: suspend () -> T = {
            withContext(dispatcher) {
                suspendTransaction(exposed) {
                    registerInterceptor(StatementMetrics(metrics))
                    connection.connection // Exposed makes it on first use without a lock, and coroutines of the transaction may be the first at once
                    val scope = Scope(this@Database, this)
                    try {
                        withContext(scope) { block() }
                    } finally {
                        scope.ended = true
                    }
                }
            }
        }
        return if (retry) this.retry.run(run) else run()
    }

    /** The transaction a coroutine is in, carried in its context so that what it starts (async, launch) joins it: Exposed's own is on the thread. */
    private class Scope(val owner: Database, val transaction: JdbcTransaction) : AbstractCoroutineContextElement(Scope) {
        @Volatile var ended = false

        companion object Key : CoroutineContext.Key<Scope>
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

/**
 * The statements' metrics, `bookaspace.db.query.duration` and `bookaspace.db.query.errors` tagged by the kind of statement, for every statement Exposed runs. Exposed
 * tells an interceptor when a statement is about to run and when it has run, and not when it failed: so a statement that has not finished by the time the next
 * one starts, or the transaction ends, is the one that failed.
 */
internal class StatementMetrics(private val metrics: BookASpaceMetrics) : StatementInterceptor {
    private class Running(val operation: String, val started: Long)

    private val running = Key<Running>()
    private var ending: Running? = null // an interceptor is made for each transaction

    private fun operationOf(type: StatementType): String =
        when (type) {
            StatementType.SELECT -> "select"
            StatementType.INSERT -> "insert"
            StatementType.UPDATE -> "update"
            StatementType.DELETE -> "delete"
            else -> "other"
        }

    private fun failed(transaction: Transaction) {
        val statement = transaction.getUserData(running) ?: return
        transaction.removeUserData(running)
        metrics.queryErrors.add(1, tags("operation" to statement.operation))
    }

    override fun beforeExecution(transaction: Transaction, context: StatementContext) {
        failed(transaction)
        transaction.putUserData(running, Running(operationOf(context.statement.type), System.nanoTime()))
    }

    override fun afterExecution(transaction: Transaction, contexts: List<StatementContext>, executedStatement: PreparedStatementApi) {
        val statement = transaction.getUserData(running) ?: return
        transaction.removeUserData(running)
        metrics.queryDuration.record((System.nanoTime() - statement.started) / 1e9, tags("operation" to statement.operation))
    }

    override fun beforeCommit(transaction: Transaction) {
        failed(transaction)
        ending = Running("commit", System.nanoTime())
    }

    override fun afterCommit(transaction: Transaction) = ended(transaction)

    override fun beforeRollback(transaction: Transaction) {
        failed(transaction)
        ending = Running("rollback", System.nanoTime())
    }

    override fun afterRollback(transaction: Transaction) = ended(transaction)

    private fun ended(transaction: Transaction) {
        val done = ending ?: return
        ending = null
        metrics.queryDuration.record((System.nanoTime() - done.started) / 1e9, tags("operation" to done.operation))
    }
}
