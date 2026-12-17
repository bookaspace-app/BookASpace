package app.bookaspace.data

import app.bookaspace.config.Configuration
import app.bookaspace.config.ConnectionString
import app.bookaspace.data.legacy.JdbcTypes
import app.bookaspace.data.legacy.Row
import app.bookaspace.data.legacy.SqlTemplate
import app.bookaspace.data.legacy.Table
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.tags
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection
import java.sql.PreparedStatement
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
 * `data.entities` (`Bookings`, `Units`, ...); queries are Exposed's DSL, run in [transaction]:
 *
 * ```
 * val units = db.transaction { Units.selectAll().where { Units.tenantId eq tenantId }.orderBy(Units.name).map { it.toOrgUnit() } }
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
    connectionString: ConnectionString,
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
        config.jdbcUrl = connectionString.jdbcUrl
        connectionString.user?.let { config.username = it }
        connectionString.password?.let { config.password = it }
        val max = connectionString.maxPoolSize ?: DEFAULT_MAX_POOL_SIZE
        config.maximumPoolSize = max
        config.minimumIdle = minOf(2, max)
        connectionString.connectionTimeoutSeconds?.let { config.connectionTimeout = it * 1000L }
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

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <T> legacyTransaction(retry: Boolean = false, block: suspend () -> T): T = transaction(retry) { block() }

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
        const val DEFAULT_MAX_POOL_SIZE = 20
        private const val BATCH_SIZE = 500
        private val poolNumber = AtomicInteger()

        /** Connects as `ConnectionStrings:db` says, which the API and the migrator cannot do without. */
        fun connect(configuration: Configuration, metrics: BookASpaceMetrics): Database =
            Database(
                ConnectionString.parse(
                    configuration["ConnectionStrings:db"]?.takeIf { it.isNotEmpty() }
                        ?: throw IllegalStateException("ConnectionStrings:db is required: everything is kept in the database.")
                ),
                metrics,
            )

        /**
         * What a statement does, which is few enough values to tag by: never the statement, which has what people
         * typed in it.
         */
        fun operationOf(sql: String?): String {
            val text = sql?.trimStart() ?: ""
            val end = text.indexOfFirst { it == ' ' || it == '\n' || it == '\r' || it == '\t' }
            val word = (if (end < 0) text else text.substring(0, end)).lowercase()
            return if (word in operations) word else "other"
        }

        private val operations = setOf("select", "insert", "update", "delete", "begin", "commit", "rollback")
    }

    // ------------------------------------------------------------------------------------------------------------------------------------------------------
    // The hand-written SQL layer that this replaces, kept so that what is not converted to Exposed yet still compiles and runs. It uses the connection of the
    // current Exposed transaction (or one of its own for a statement outside any), so old and new code in one transaction are in the same transaction. Convert a
    // call to `transaction { ... }` with Exposed's DSL, and the last one to go takes this with it (see "New core: how to convert a slice" in REFACTOR.md).
    // ------------------------------------------------------------------------------------------------------------------------------------------------------

    /** Runs [work] on the connection of the transaction the caller is in, or of one made for it. */
    private suspend fun <R> withConnection(work: (Connection) -> R): R = transaction { val raw = connection.connection as Connection; synchronized(raw) { work(raw) } }

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <T> query(sql: String, vararg args: Any?, map: (Row) -> T): List<T> = runQuery(SqlTemplate.positional(sql, args.asList()), map)

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <T> query(sql: String, named: Map<String, Any?>, map: (Row) -> T): List<T> = runQuery(SqlTemplate.named(sql, named), map)

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <T : Any> queryOne(sql: String, vararg args: Any?, map: (Row) -> T): T? = runQuery(SqlTemplate.positional(sql, args.asList()), map).firstOrNull()

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <T : Any> queryOne(sql: String, named: Map<String, Any?>, map: (Row) -> T): T? = runQuery(SqlTemplate.named(sql, named), map).firstOrNull()

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun count(sql: String, vararg args: Any?): Long = runQuery(SqlTemplate.positional(sql, args.asList())) { it.long(1) }.firstOrNull() ?: 0L

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun count(sql: String, named: Map<String, Any?>): Long = runQuery(SqlTemplate.named(sql, named)) { it.long(1) }.firstOrNull() ?: 0L

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun exists(sql: String, vararg args: Any?): Boolean = runQuery(SqlTemplate.positional(sql, args.asList())) { true }.isNotEmpty()

    private suspend fun <T> runQuery(statement: SqlTemplate, map: (Row) -> T): List<T> =
        withConnection { connection ->
            connection.prepare(statement).use { ps ->
                val results = timed(statement.sql) { ps.executeQuery() }
                results.use {
                    val row = Row(it)
                    val rows = ArrayList<T>()
                    while (it.next()) rows += map(row)
                    rows
                }
            }
        }

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun execute(sql: String, vararg args: Any?): Int = execute(SqlTemplate.positional(sql, args.asList()))

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun execute(sql: String, named: Map<String, Any?>): Int = execute(SqlTemplate.named(sql, named))

    private suspend fun execute(statement: SqlTemplate): Int =
        withConnection { connection -> connection.prepare(statement).use { ps -> timed(statement.sql) { ps.executeUpdate() } } }

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun executeBatch(sql: String, rows: List<List<Any?>>) {
        if (rows.isEmpty()) return
        val statements = rows.map { SqlTemplate.positional(sql, it) }
        val text = statements.first().sql
        require(statements.all { it.sql == text }) { "A batch can't have lists as parameters that are not the same length in every row." }
        transaction {
            withConnection { connection ->
                connection.prepareStatement(text).use { ps ->
                    for (statement in statements) {
                        statement.values.forEachIndexed { i, value -> JdbcTypes.bind(ps, i + 1, value) }
                        ps.addBatch()
                    }
                    timed(text) { ps.executeBatch() }
                }
            }
        }
    }

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <E : Any> insert(table: Table<E>, entity: E) {
        execute(table.insertSql(), *valuesOf(table.columns, entity))
    }

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <E : Any> insertAll(table: Table<E>, entities: List<E>) {
        for (chunk in entities.chunked(BATCH_SIZE)) {
            executeBatch(table.insertSql(), chunk.map { valuesOf(table.columns, it).asList() })
        }
    }

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <E : Any> update(table: Table<E>, entity: E): Int {
        val columns = table.columns.filter { !it.isPrimaryKey } + table.primaryKey
        return execute(table.updateSql(), *valuesOf(columns, entity))
    }

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <E : Any> delete(table: Table<E>, id: Any): Int = execute("DELETE FROM ${table.sql} WHERE ${table.primaryKey.sql} = ?", id)

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <E : Any> find(table: Table<E>, id: Any): E? =
        queryOne("SELECT ${table.columnList()} FROM ${table.sql} WHERE ${table.primaryKey.sql} = ?", id) { table.read(it) }

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <E : Any> select(table: Table<E>, tail: String = "", vararg args: Any?): List<E> =
        query("SELECT ${table.columnList()} FROM ${table.sql} $tail", *args) { table.read(it) }

    @Deprecated("The hand-written SQL layer is going: use Exposed in db.transaction { }")
    suspend fun <E : Any> selectOne(table: Table<E>, tail: String = "", vararg args: Any?): E? = select(table, tail, *args).firstOrNull()

    private fun <E : Any> valuesOf(columns: List<app.bookaspace.data.legacy.Column<E, *>>, entity: E): Array<Any?> = Array(columns.size) { columns[it].valueOf(entity) }

    private fun Connection.prepare(statement: SqlTemplate): PreparedStatement {
        val ps = prepareStatement(statement.sql)
        try {
            statement.values.forEachIndexed { i, value -> JdbcTypes.bind(ps, i + 1, value) }
        } catch (e: Throwable) {
            ps.close()
            throw e
        }
        return ps
    }

    private inline fun <T> timed(sql: String, work: () -> T): T {
        val operation = operationOf(sql)
        val start = System.nanoTime()
        val result =
            try {
                work()
            } catch (e: Throwable) {
                metrics.queryErrors.add(1, tags("operation" to operation))
                throw e
            }
        metrics.queryDuration.record((System.nanoTime() - start) / 1e9, tags("operation" to operation))
        return result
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
