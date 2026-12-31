package app.bookaspace.data

import app.bookaspace.testing.TestDatabase
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the booking rules rely on from TiDB, whatever tables the API goes on to use. How times are stored and read is in [RepositoryTests], and a transaction
 * that does not finish is in [TransactionTests].
 */
class DatabaseTests {
    private object Stamps : Table("Stamp") {
        val id = integer("Id")
        override val primaryKey = PrimaryKey(id)
    }

    @Test
    fun `Transactions default to repeatable read and are pessimistic`() = runBlocking {
        TestDatabase.create().use { database ->
            val db = database.connect()

            // The booking rules depend on both, see docs/adr/spikes/s3-tidb-concurrency
            val isolation = db.transaction {
                exec("SELECT @@transaction_isolation") {
                    it.next()
                    it.getString(1)
                }
            }
            val mode = db.transaction {
                exec("SELECT @@tidb_txn_mode") {
                    it.next()
                    it.getString(1)
                }
            }
            assertEquals("REPEATABLE-READ", isolation)
            assertEquals("pessimistic", mode)
        }
    }

    @Test
    fun `Selects lock rows in a transaction until it ends, and the next transaction waits for them`() = runBlocking {
        TestDatabase.create().use { database ->
            val db = database.connect()
            db.transaction {
                exec("CREATE TABLE `Stamp` (`Id` int NOT NULL, PRIMARY KEY (`Id`))")
                Stamps.insert { it[id] = 1 }
            }
            val order = java.util.Collections.synchronizedList(mutableListOf<String>())

            coroutineScope {
                val first = async {
                    db.transaction {
                        check(Stamps.selectAll().where { Stamps.id eq 1 }.forUpdate().toList().isNotEmpty())
                        order += "first has the lock"
                        delay(600)
                        order += "first is done"
                    }
                }
                delay(200)
                val second = async {
                    db.transaction {
                        check(Stamps.selectAll().where { Stamps.id eq 1 }.forUpdate().toList().isNotEmpty())
                        order += "second has the lock"
                    }
                }
                first.await()
                second.await()
            }

            assertEquals(listOf("first has the lock", "first is done", "second has the lock"), order)
        }
    }
}
