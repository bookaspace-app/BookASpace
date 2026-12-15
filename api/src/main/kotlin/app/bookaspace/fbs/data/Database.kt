package app.bookaspace.fbs.data

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.config.ConnectionString
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.telemetry.tags
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection
import java.sql.PreparedStatement
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The database: a pool of connections to MySQL or TiDB, and the statements run on them, which replaces SqlSugar. There is
 * no ORM. Statements are SQL, and what comes back is mapped by a lambda.
 *
 * Every function suspends, and runs on [dispatcher] (the IO dispatcher), as JDBC blocks.
 *
 * ```
 * // Positional or named parameters, and a mapper for each row
 * val names = db.query("SELECT Name FROM Facility WHERE TenantId = ? AND AvailableToAll = ?", tenantId, true) { it.string("Name") }
 * val one = db.queryOne("SELECT * FROM Facility WHERE Id = :id", mapOf("id" to id), Facilities::read)
 * val changed = db.execute("UPDATE Facility SET Name = ? WHERE Id = ?", "Gym", id)
 *
 * // A transaction. Everything inside it, however deep, goes through its one connection
 * db.transaction {
 *     val facility = db.queryOne("SELECT ... FOR UPDATE", id) { Facilities.read(it) }
 *     db.insert(Bookings, booking)
 * }
 * ```
 *
 * ### Transactions
 *
 * [transaction] puts its connection in the coroutine context, so every call to this [Database] made from inside it, in the
 * same coroutine or in a child one, runs in the transaction, and a call made outside any transaction gets a connection
 * of its own for the one statement. So service code can use `db.query` the same way whether it is in one or not. A
 * `transaction` inside another one is part of it (there are no savepoints): the outer one decides whether it is kept.
 *
 * The connection is not to be used from two coroutines at once, and so what runs in a transaction at the same time
 * (children made with `async`, say) takes turns. What is let out of the transaction, by launching in another scope but
 * with the context copied, cannot use it after it has ended: that is an error and not a statement on a connection
 * that has gone back to the pool and been given to somebody else. A transaction of one [Database] is not one of another.
 *
 * Isolation and locking are what the server has by default, which for TiDB is repeatable read and pessimistic
 * transactions, so `SELECT ... FOR UPDATE` takes locks that are held to the end of the transaction. TiDB has
 * no `SKIP LOCKED`.
 *
 * ### Times
 *
 * An `Instant` or `OffsetDateTime` is stored as the UTC wall clock time of a `datetime`, and read back as that, on any
 * JVM time zone. See [JdbcTypes] for what is stored of the fraction of a second, and for every type a parameter can be.
 *
 * Each statement is timed and counted by its kind (`select`, `insert`, ...: never by its text) in [FbsMetrics].
 */
class Database(
    connectionString: ConnectionString,
    private val metrics: FbsMetrics,
    poolName: String = "fbs-db",
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AutoCloseable {
    private val pool: HikariDataSource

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
    }

    // Queries

    /** Runs a query with `?` in it, and the [args] for them in order, and maps every row. A list becomes several `?` (`IN (?)`). */
    suspend fun <T> query(sql: String, vararg args: Any?, map: (Row) -> T): List<T> =
        runQuery(SqlTemplate.positional(sql, args.asList()), map)

    /** Runs a query with `:name` in it, and the values for the names. */
    suspend fun <T> query(sql: String, named: Map<String, Any?>, map: (Row) -> T): List<T> =
        runQuery(SqlTemplate.named(sql, named), map)

    /** The first row of a query, mapped, or null if there is none, as C#'s `FirstAsync` was. Put a `LIMIT 1` on it if it can have many. */
    suspend fun <T : Any> queryOne(sql: String, vararg args: Any?, map: (Row) -> T): T? =
        query(sql, *args, map = map).firstOrNull()

    suspend fun <T : Any> queryOne(sql: String, named: Map<String, Any?>, map: (Row) -> T): T? =
        query(sql, named, map).firstOrNull()

    /** The number a `SELECT COUNT(...)` gives: the first column of its first row. */
    suspend fun count(sql: String, vararg args: Any?): Long = queryOne(sql, *args) { it.long(1) } ?: 0L

    suspend fun count(sql: String, named: Map<String, Any?>): Long = queryOne(sql, named) { it.long(1) } ?: 0L

    /** Whether a query has any row. */
    suspend fun exists(sql: String, vararg args: Any?): Boolean = query(sql, *args) { true }.isNotEmpty()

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

    // Changes

    /** Runs an `INSERT`, `UPDATE`, `DELETE` or other statement, and gives the number of rows it matched (not only those it changed, as MySQL's own count has it). */
    suspend fun execute(sql: String, vararg args: Any?): Int = execute(SqlTemplate.positional(sql, args.asList()))

    suspend fun execute(sql: String, named: Map<String, Any?>): Int = execute(SqlTemplate.named(sql, named))

    private suspend fun execute(statement: SqlTemplate): Int =
        withConnection { connection ->
            connection.prepare(statement).use { ps -> timed(statement.sql) { ps.executeUpdate() } }
        }

    /**
     * Runs one statement for every row of values, as one transaction: all of them, or none, are done. The statements
     * are sent together where the driver can (a multi-row `INSERT`), so there is no count for each row.
     */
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

    // Entities, for the simple cases. See Table

    /** Inserts [entity] into [table]. */
    suspend fun <E : Any> insert(table: Table<E>, entity: E) {
        execute(table.insertSql(), *valuesOf(table.columns, entity))
    }

    /** Inserts all of [entities], in batches, as one transaction. */
    suspend fun <E : Any> insertAll(table: Table<E>, entities: List<E>) {
        for (chunk in entities.chunked(BATCH_SIZE)) {
            executeBatch(table.insertSql(), chunk.map { valuesOf(table.columns, it).asList() })
        }
    }

    /** Updates every column but the primary key of the row [entity] has the key of. Gives how many rows that matched: 0 if there is none. */
    suspend fun <E : Any> update(table: Table<E>, entity: E): Int {
        val columns = table.columns.filter { !it.isPrimaryKey } + table.primaryKey
        return execute(table.updateSql(), *valuesOf(columns, entity))
    }

    /** Deletes the row with the primary key [id]. Gives how many rows there were: 0 or 1. */
    suspend fun <E : Any> delete(table: Table<E>, id: Any): Int = execute("DELETE FROM ${table.sql} WHERE ${table.primaryKey.sql} = ?", id)

    /** The entity with the primary key [id], or null. */
    suspend fun <E : Any> find(table: Table<E>, id: Any): E? =
        queryOne("SELECT ${table.columnList()} FROM ${table.sql} WHERE ${table.primaryKey.sql} = ?", id) { table.read(it) }

    /** The entities of [table] that [tail] says, which is what comes after the table name: `select(Bookings, "WHERE TenantId = ? ORDER BY StartUtc", tenantId)`. */
    suspend fun <E : Any> select(table: Table<E>, tail: String = "", vararg args: Any?): List<E> =
        query("SELECT ${table.columnList()} FROM ${table.sql} $tail", *args) { table.read(it) }

    /** The first of those, or null. */
    suspend fun <E : Any> selectOne(table: Table<E>, tail: String = "", vararg args: Any?): E? = select(table, tail, *args).firstOrNull()

    private fun <E : Any> valuesOf(columns: List<Column<E, *>>, entity: E): Array<Any?> = Array(columns.size) { columns[it].valueOf(entity) }

    // Transactions

    /**
     * Runs [block] in a transaction on one connection, and commits it when [block] returns. If [block] throws, or the
     * coroutine is cancelled, it is rolled back. Inside another transaction of this database it is a part of that.
     *
     * With [retry] a transaction that the database turned away (a deadlock, a lock wait that took too long, "pessimistic lock
     * retry limit reached", a write conflict) is run again, so [block] has to be the whole of it, from taking the locks, and must not do
     * anything outside the database that can't be done twice. See [TransactionRetry]. It can not be asked of a
     * transaction that is inside another.
     */
    suspend fun <T> transaction(retry: Boolean = false, block: suspend () -> T): T {
        val existing = currentTransaction()
        if (existing != null) {
            require(!retry) { "A transaction inside another can't be run again by itself: the outer one has to ask for retry." }
            existing.requireActive()
            return block()
        }

        return if (retry) this.retry.run { runTransaction(block) } else runTransaction(block)
    }

    /** Whether the code calling is in a transaction of this database. */
    suspend fun inTransaction(): Boolean = currentTransaction() != null

    private suspend fun currentTransaction(): TransactionElement? = currentCoroutineContext()[TransactionElement]?.takeIf { it.database === this }

    private suspend fun <T> runTransaction(block: suspend () -> T): T {
        val connection =
            withContext(dispatcher) {
                pool.connection.also {
                    try {
                        timed("begin") { it.autoCommit = false }
                    } catch (e: Throwable) {
                        it.close()
                        throw e
                    }
                }
            }
        val transaction = TransactionElement(this, connection)
        try {
            val result = withContext(transaction) { block() }
            transaction.lock.withLock {
                withContext(dispatcher) { timed("commit") { connection.commit() } }
            }
            return result
        } catch (e: Throwable) {
            withContext(NonCancellable + dispatcher) {
                try {
                    timed("rollback") { connection.rollback() }
                } catch (rollbackFailure: Throwable) {
                    e.addSuppressed(rollbackFailure)
                }
            }
            throw e
        } finally {
            // From here a coroutine that has kept the context can't use the connection, which is going back to the pool
            transaction.finish()
            withContext(NonCancellable + dispatcher) {
                try {
                    connection.autoCommit = true
                } catch (_: Exception) {
                    // The pool resets it when the connection is closed; a connection that is broken is discarded
                }
                connection.close()
            }
        }
    }

    private class TransactionElement(val database: Database, val connection: Connection) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<TransactionElement>

        /** What uses [connection] holds this, so that coroutines of the transaction that run at once take turns. */
        val lock = Mutex()

        @Volatile private var finished = false

        fun requireActive() = check(!finished) { "The transaction has ended: a coroutine that outlived it used its context." }

        fun finish() {
            finished = true
        }
    }

    private suspend fun <R> withConnection(work: (Connection) -> R): R {
        val transaction = currentTransaction()
        if (transaction != null) {
            return transaction.lock.withLock {
                transaction.requireActive()
                withContext(dispatcher) { work(transaction.connection) }
            }
        }

        return withContext(dispatcher) { pool.connection.use(work) }
    }

    // The rest

    /** Runs a trivial statement, to know that the database answers. */
    suspend fun ping() {
        query("SELECT 1") { it.int(1) }
    }

    /** Closes the pool: what is running is let finish, and nothing can be started after. */
    override fun close() {
        pool.close()
    }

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

    /** Runs [work], the call to the database, and records how long it took, or that it failed. */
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

    companion object {
        const val DEFAULT_MAX_POOL_SIZE = 20
        private const val BATCH_SIZE = 500
        private val poolNumber = AtomicInteger()

        /** Connects as `ConnectionStrings:db` says, which the API and the migrator cannot do without. */
        fun connect(configuration: Configuration, metrics: FbsMetrics): Database =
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
}
