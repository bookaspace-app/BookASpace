package app.bookaspace.fbs.data.legacy

import app.bookaspace.fbs.data.IntEnum
import app.bookaspace.fbs.data.intEnumOf
import java.time.Instant
import java.util.UUID

/**
 * One column of a table, as it is declared once in the table's definition: its name and SQL type (which are what the
 * schema is made from, compared with, and validated against), whether it can be null, how it is taken from an entity to
 * be stored and how it is read back.
 *
 * `V` is the Kotlin type, and is nullable for a column that can be null. The columns of a table are properties of its
 * object, named as the entity's: `Bookings.startUtc` is the `StartUtc` column.
 *
 * @property sqlType as the database reports it, such as `varchar(36)`, `int`, `tinyint(1)`, `datetime` or `datetime(6)`.
 */
class Column<E : Any, V> internal constructor(
    val table: Table<E>,
    val name: String,
    val sqlType: String,
    val nullable: Boolean,
    internal val getter: (E) -> V,
    internal val reader: (Row, String) -> V,
) {
    /** Whether this is the table's primary key. */
    var isPrimaryKey: Boolean = false
        private set

    /** The name as it is written in SQL, in backticks: some are words that SQL keeps, such as `Group`. */
    val sql: String = quote(name)

    /** The value of this column in [entity], as it is to be bound. */
    fun valueOf(entity: E): V = getter(entity)

    fun read(row: Row): V = reader(row, name)

    /** Makes this the primary key. Only one column can be. */
    fun primaryKey(): Column<E, V> {
        check(!nullable) { "$name is nullable, so it can't be the primary key." }
        table.setPrimaryKey(this)
        isPrimaryKey = true
        return this
    }

    /** This column in an index, in ascending order. */
    fun asc(): IndexColumn<E> = IndexColumn(this, descending = false)

    /** This column in an index, in descending order. */
    fun desc(): IndexColumn<E> = IndexColumn(this, descending = true)

    /** `` `Table`.`Column` `` or `` alias.`Column` ``, to avoid a name being taken for another's in a join. */
    fun qualified(alias: String? = null): String = "${alias ?: table.sql}.$sql"

    override fun toString(): String = "${table.tableName}.$name"
}

/** A column in an index, and which way it is ordered. */
class IndexColumn<E : Any>(val column: Column<E, *>, val descending: Boolean)

/** An index of a table, such as `UX_Facility_TenantId_Name`. Unique ones are what stop duplicates, so they are not optional. */
class Index<E : Any>(val name: String, val columns: List<IndexColumn<E>>, val unique: Boolean) {
    val columnNames: List<String> get() = columns.map { it.column.name }
}

/**
 * What a table is, declared once for each entity: its name, columns and indexes, and how a row is turned into an entity.
 * Everything that has to know the shape of the schema is driven by this: creating it, comparing a database with it,
 * checking at start-up that it is there, and the statements [Database.insert], [Database.update] and [Database.find] write.
 *
 * ```
 * object Facilities : Table<Facility>("Facility") {
 *     val id = uuid("Id", Facility::id).primaryKey()
 *     val tenantId = uuid("TenantId", Facility::tenantId)
 *     val name = string("Name", 100, Facility::name)
 *     val group = stringOrNull("Group", 100, Facility::group)
 *
 *     init { uniqueIndex("UX_Facility_TenantId_Name", tenantId, name) }
 *
 *     override fun read(row: Row) = Facility(id = row[id], tenantId = row[tenantId], name = row[name], group = row[group])
 * }
 * ```
 *
 * The order the columns are declared in is the order they are in the table, and the order the indexes are declared in
 * is the order they are created in.
 */
abstract class Table<E : Any>(val tableName: String) {
    private val columnList = mutableListOf<Column<E, *>>()
    private val indexList = mutableListOf<Index<E>>()
    private var primaryKeyColumn: Column<E, *>? = null

    val columns: List<Column<E, *>> get() = columnList

    val indexes: List<Index<E>> get() = indexList

    /** The primary key: every table has exactly one column for it. */
    val primaryKey: Column<E, *> get() = checkNotNull(primaryKeyColumn) { "Table $tableName has no primary key." }

    /** The name as it is written in SQL, in backticks. */
    val sql: String = quote(tableName)

    /** Takes an entity from the current row of a result that has every column of the table, with the names they have. */
    abstract fun read(row: Row): E

    /**
     * The columns of the table for a select list, in the order they are declared in: `` `Id`, `TenantId`, ... ``. With an
     * [alias], as in `SELECT ${Bookings.columnList("b")} FROM Booking b`, each is qualified with it.
     */
    fun columnList(alias: String? = null): String =
        columnList.joinToString(", ") { if (alias == null) it.sql else "$alias.${it.sql}" }

    private val insert: String by lazy {
        "INSERT INTO $sql (${columnList()}) VALUES (${columnList.joinToString(", ") { "?" }})"
    }

    private val update: String by lazy {
        val changing = columnList.filter { !it.isPrimaryKey }
        check(changing.isNotEmpty()) { "Table $tableName has nothing but its primary key, so there is nothing to update." }
        "UPDATE $sql SET ${changing.joinToString(", ") { "${it.sql} = ?" }} WHERE ${primaryKey.sql} = ?"
    }

    internal fun insertSql(): String = insert

    /** The columns to bind, in order, are those that are not the primary key, and then it. */
    internal fun updateSql(): String = update

    internal fun setPrimaryKey(column: Column<E, *>) {
        check(primaryKeyColumn == null) { "Table $tableName already has the primary key ${primaryKeyColumn?.name}." }
        primaryKeyColumn = column
    }

    @PublishedApi
    internal fun <V> addColumn(
        name: String,
        sqlType: String,
        nullable: Boolean,
        getter: (E) -> V,
        reader: (Row, String) -> V,
    ): Column<E, V> {
        check(columnList.none { it.name.equals(name, ignoreCase = true) }) { "Table $tableName already has a column $name." }
        return Column(this, name, sqlType, nullable, getter, reader).also { columnList += it }
    }

    // Columns. The ...OrNull ones can be null.

    /** A `varchar(36)` holding the lower case hyphenated text of the UUID. */
    protected fun uuid(name: String, get: (E) -> UUID): Column<E, UUID> = addColumn(name, "varchar(36)", false, get, Row::uuid)

    protected fun uuidOrNull(name: String, get: (E) -> UUID?): Column<E, UUID?> = addColumn(name, "varchar(36)", true, get, Row::uuidOrNull)

    protected fun string(name: String, length: Int, get: (E) -> String): Column<E, String> =
        addColumn(name, "varchar($length)", false, get, Row::string)

    protected fun stringOrNull(name: String, length: Int, get: (E) -> String?): Column<E, String?> =
        addColumn(name, "varchar($length)", true, get, Row::stringOrNull)

    protected fun text(name: String, get: (E) -> String): Column<E, String> = addColumn(name, "text", false, get, Row::string)

    protected fun int(name: String, get: (E) -> Int): Column<E, Int> = addColumn(name, "int", false, get, Row::int)

    protected fun intOrNull(name: String, get: (E) -> Int?): Column<E, Int?> = addColumn(name, "int", true, get, Row::intOrNull)

    /** A `tinyint(1)`. */
    protected fun bool(name: String, get: (E) -> Boolean): Column<E, Boolean> = addColumn(name, "tinyint(1)", false, get, Row::boolean)

    /** A UTC `datetime`, or with [microseconds] a `datetime(6)`. See [JdbcTypes] for what is kept of the fraction of a second. */
    protected fun instant(name: String, microseconds: Boolean = false, get: (E) -> Instant): Column<E, Instant> =
        addColumn(name, if (microseconds) "datetime(6)" else "datetime", false, get, Row::instant)

    protected fun instantOrNull(name: String, microseconds: Boolean = false, get: (E) -> Instant?): Column<E, Instant?> =
        addColumn(name, if (microseconds) "datetime(6)" else "datetime", true, get, Row::instantOrNull)

    /** An `int` holding the [IntEnum.value]. */
    protected inline fun <reified V> intEnum(name: String, noinline get: (E) -> V): Column<E, V> where V : Enum<V>, V : IntEnum =
        addColumn(name, "int", false, get) { row, label -> row.intEnum<V>(label) }

    // Indexes

    protected fun index(name: String, vararg columns: Column<E, *>): Index<E> = addIndex(name, columns.map { it.asc() }, unique = false)

    protected fun index(name: String, vararg columns: IndexColumn<E>): Index<E> = addIndex(name, columns.toList(), unique = false)

    /** A unique index, which the database holds to: no two rows can have the same values in these columns. A null is not the same as another null. */
    protected fun uniqueIndex(name: String, vararg columns: Column<E, *>): Index<E> =
        addIndex(name, columns.map { it.asc() }, unique = true)

    private fun addIndex(name: String, columns: List<IndexColumn<E>>, unique: Boolean): Index<E> {
        require(columns.isNotEmpty()) { "Index $name has no columns." }
        check(indexList.none { it.name.equals(name, ignoreCase = true) }) { "Table $tableName already has an index $name." }
        return Index(name, columns, unique).also { indexList += it }
    }

    override fun toString(): String = "Table($tableName)"
}

internal fun quote(identifier: String): String = "`" + identifier.replace("`", "``") + "`"
