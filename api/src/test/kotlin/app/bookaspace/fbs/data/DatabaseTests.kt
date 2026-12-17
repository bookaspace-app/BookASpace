package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.legacy.*
import app.bookaspace.fbs.testing.TestDatabase
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.TimeZone
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/** What the API relies on from the database layer and TiDB, whatever tables it goes on to use. */
class DatabaseTests {
    private val singapore9Am = OffsetDateTime.of(2026, 3, 7, 9, 0, 0, 0, ZoneOffset.ofHours(8))
    private val utc1Am = Instant.parse("2026-03-07T01:00:00Z")

    data class Stamp(val id: Int, val at: Instant, val precise: Instant? = null)

    object Stamps : Table<Stamp>("Stamp") {
        val id = int("Id", Stamp::id).primaryKey()
        val at = instant("At", get = Stamp::at)
        val precise = instantOrNull("Precise", microseconds = true, get = Stamp::precise)

        override fun read(row: Row) = Stamp(row[id], row[at], row[precise])
    }

    private suspend fun withStampTable(block: suspend (Database) -> Unit) {
        TestDatabase.create().use { database ->
            val db = database.connect()
            db.execute("CREATE TABLE `Stamp` (`Id` int NOT NULL, `At` datetime NOT NULL, `Precise` datetime(6) NULL, PRIMARY KEY (`Id`))")
            block(db)
        }
    }

    @Test
    fun `Times are stored as UTC whatever offset they come with`() = runBlocking {
        withStampTable { db ->
            db.execute("INSERT INTO Stamp (Id, At) VALUES (?, ?)", 1, singapore9Am)

            // The database holds the UTC wall clock time...
            assertEquals("2026-03-07 01:00:00", db.queryOne("SELECT CAST(At AS CHAR) FROM Stamp WHERE Id = 1") { it.string(1) })
            // ...and it comes back as the same instant, in UTC
            val stamp = db.find(Stamps, 1)!!
            assertEquals(utc1Am, stamp.at)
            assertEquals(ZoneOffset.UTC, db.queryOne("SELECT At FROM Stamp WHERE Id = 1") { it.offsetDateTime("At") }!!.offset)
        }
    }

    @Test
    fun `Times in queries are compared as the same instant in any offset`() = runBlocking {
        withStampTable { db ->
            db.insert(Stamps, Stamp(1, utc1Am))

            assertEquals(1, db.count("SELECT COUNT(*) FROM Stamp WHERE At = ?", singapore9Am))
            assertEquals(1, db.count("SELECT COUNT(*) FROM Stamp WHERE At = ?", singapore9Am.toInstant()))
            assertEquals(1, db.count("SELECT COUNT(*) FROM Stamp WHERE At = ?", singapore9Am.atZoneSameInstant(java.time.ZoneId.of("America/New_York"))))
        }
    }

    /**
     * The JVM's own time zone must make no difference: the driver would convert a java.sql.Timestamp by it, so nothing
     * of that kind goes to it. America/Los_Angeles is used for the hour that happens twice, and Asia/Kolkata for an
     * offset that is not a whole hour.
     */
    @Test
    fun `The time zone of the JVM makes no difference to what is stored or read`() = runBlocking {
        val original = TimeZone.getDefault()
        try {
            for (zone in listOf("America/Los_Angeles", "Asia/Kolkata", "Pacific/Auckland", "UTC")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                withStampTable { db ->
                    // 01:30 in Los Angeles happens twice on 2026-11-01, an hour apart, and is two different instants
                    val pdt = Instant.parse("2026-11-01T08:30:00Z")
                    val pst = Instant.parse("2026-11-01T09:30:00Z")
                    // 02:30 in Los Angeles on 2026-03-08 does not happen, and that day's UTC time is kept all the same
                    val gap = Instant.parse("2026-03-08T10:30:00Z")
                    db.insertAll(Stamps, listOf(Stamp(1, pdt), Stamp(2, pst), Stamp(3, gap)))

                    val stored = db.query("SELECT CAST(At AS CHAR) FROM Stamp ORDER BY Id") { it.string(1) }
                    assertEquals(listOf("2026-11-01 08:30:00", "2026-11-01 09:30:00", "2026-03-08 10:30:00"), stored, "stored, in $zone")
                    assertEquals(listOf(pdt, pst, gap), db.select(Stamps, "ORDER BY Id").map { it.at }, "read, in $zone")
                    assertEquals(3, db.count("SELECT COUNT(*) FROM Stamp WHERE At IN (?)", listOf(pdt, pst, gap)))
                }
            }
        } finally {
            TimeZone.setDefault(original)
        }
    }

    /**
     * MySqlConnector sent the microseconds of a time, and left a `datetime`, which has whole seconds, to the server to round, so
     * that is what is done here.
     */
    @Test
    fun `A fraction of a second is rounded by the server in a datetime and kept to microseconds in a datetime(6)`() = runBlocking {
        withStampTable { db ->
            db.insert(Stamps, Stamp(1, Instant.parse("2026-03-07T01:00:00.499999999Z"), Instant.parse("2026-03-07T01:00:00.499999999Z")))
            db.insert(Stamps, Stamp(2, Instant.parse("2026-03-07T01:00:00.5Z"), Instant.parse("2026-03-07T01:00:00.123456789Z")))
            db.insert(Stamps, Stamp(3, Instant.parse("2026-03-07T23:59:59.9Z")))

            assertEquals(
                listOf("2026-03-07 01:00:00", "2026-03-07 01:00:01", "2026-03-08 00:00:00"),
                db.query("SELECT CAST(At AS CHAR) FROM Stamp ORDER BY Id") { it.string(1) },
            )
            assertEquals(
                listOf("2026-03-07 01:00:00.499999", "2026-03-07 01:00:00.123456", null),
                db.query("SELECT CAST(Precise AS CHAR) FROM Stamp ORDER BY Id") { it.stringOrNull(1) },
            )
            assertEquals(Instant.parse("2026-03-07T01:00:00.123456Z"), db.find(Stamps, 2)!!.precise)
        }
    }

    @Test
    fun `A transaction that does not finish is rolled back`() = runBlocking {
        withStampTable { db ->
            assertFailsWith<IllegalStateException> {
                db.legacyTransaction {
                    db.insert(Stamps, Stamp(1, utc1Am))
                    assertEquals(1, db.count("SELECT COUNT(*) FROM Stamp"))
                    error("Leaving without committing")
                }
            }

            assertEquals(0, db.count("SELECT COUNT(*) FROM Stamp"))
        }
    }

    @Test
    fun `Transactions default to repeatable read and are pessimistic`() = runBlocking {
        TestDatabase.create().use { database ->
            val db = database.connect()

            // The booking rules depend on both, see docs/adr/spikes/s3-tidb-concurrency
            assertEquals("REPEATABLE-READ", db.queryOne("SELECT @@transaction_isolation") { it.string(1) })
            assertEquals("pessimistic", db.queryOne("SELECT @@tidb_txn_mode") { it.string(1) })
        }
    }

    @Test
    fun `Selects lock rows in a transaction until it ends, and the next transaction waits for them`() = runBlocking {
        withStampTable { db ->
            db.insert(Stamps, Stamp(1, utc1Am))
            val order = java.util.Collections.synchronizedList(mutableListOf<String>())

            coroutineScope {
            val first = async {
                db.legacyTransaction {
                    db.queryOne("SELECT Id FROM Stamp WHERE Id = 1 FOR UPDATE") { it.int(1) }
                    order += "first has the lock"
                    delay(600)
                    order += "first is done"
                }
            }
            delay(200)
            val second = async {
                db.legacyTransaction {
                    db.queryOne("SELECT Id FROM Stamp WHERE Id = 1 FOR UPDATE") { it.int(1) }
                    order += "second has the lock"
                }
            }
            first.await()
            second.await()
            }

            assertEquals(listOf("first has the lock", "first is done", "second has the lock"), order)
        }
    }

    @Test
    fun `Parameters are bound by type and nulls are nulls`() = runBlocking {
        TestDatabase.create().use { database ->
            val db = database.connect()
            val id = UUID.randomUUID()

            val row =
                db.queryOne("SELECT ? AS a, ? AS b, ? AS c, ? AS d, ? AS e, ? AS f", id, true, 7L, "text", null, TenantRoleForTest.Admin) {
                    listOf(it.uuid("a"), it.boolean("b"), it.long("c"), it.string("d"), it.stringOrNull("e"), it.int("f"))
                }

            assertEquals(listOf(id, true, 7L, "text", null, 2), row)
            assertNull(db.queryOne("SELECT 1 FROM DUAL WHERE 1 = 0") { it.int(1) })
        }
    }

    private enum class TenantRoleForTest(override val value: Int) : IntEnum { Member(1), Admin(2) }

    @Test
    fun `A parameter of a type with no clear meaning is refused rather than left to the driver`(): Unit = runBlocking {
        TestDatabase.create().use { database ->
            val db = database.connect()

            val local = assertFailsWith<IllegalArgumentException> { db.query("SELECT ?", LocalDateTime.now()) { it.string(1) } }
            assertTrue("no time zone" in local.message!!)
            assertFailsWith<IllegalArgumentException> { db.query("SELECT ?", java.util.Date()) { it.string(1) } }
            assertFailsWith<IllegalArgumentException> { db.query("SELECT ?", Thread.State.NEW) { it.string(1) } }
        }
    }
}
