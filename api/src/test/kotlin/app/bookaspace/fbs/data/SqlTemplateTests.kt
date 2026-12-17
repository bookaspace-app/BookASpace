package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.legacy.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SqlTemplateTests {
    private fun positional(sql: String, vararg args: Any?) = SqlTemplate.positional(sql, args.asList())

    @Test
    fun `Positional parameters are left as they are`() {
        val t = positional("SELECT * FROM T WHERE A = ? AND B = ?", 1, "x")

        assertEquals("SELECT * FROM T WHERE A = ? AND B = ?", t.sql)
        assertEquals(listOf<Any?>(1, "x"), t.values)
    }

    @Test
    fun `A list becomes a list of placeholders`() {
        val t = positional("WHERE Id IN (?) AND X = ? AND Y IN (?)", listOf(1, 2, 3), "x", setOf("a"))

        assertEquals("WHERE Id IN (?, ?, ?) AND X = ? AND Y IN (?)", t.sql)
        assertEquals(listOf<Any?>(1, 2, 3, "x", "a"), t.values)
    }

    @Test
    fun `An empty list is refused`() {
        assertFailsWith<IllegalArgumentException> { positional("WHERE Id IN (?)", emptyList<Int>()) }
    }

    @Test
    fun `The number of values has to be the number of question marks`() {
        assertFailsWith<IllegalArgumentException> { positional("SELECT ?, ?", 1) }
        assertFailsWith<IllegalArgumentException> { positional("SELECT ?", 1, 2) }
    }

    @Test
    fun `Quotes, backticks and comments are left alone`() {
        val t =
            positional(
                "SELECT '?' , \"?\", `a?b`, 'it''s ?', '\\'?' /* ? */ -- ? \n , ? # ?\n, ?",
                1,
                2,
            )

        assertEquals(listOf<Any?>(1, 2), t.values)
        assertEquals("SELECT '?' , \"?\", `a?b`, 'it''s ?', '\\'?' /* ? */ -- ? \n , ? # ?\n, ?", t.sql)
    }

    @Test
    fun `A colon in positional SQL is not a parameter`() {
        val t = positional("SELECT @a := ?, ':x'", 5)

        assertEquals("SELECT @a := ?, ':x'", t.sql)
    }

    @Test
    fun `Named parameters become question marks in the order they appear, and one name can be used twice`() {
        val t = SqlTemplate.named("SELECT * FROM T WHERE A = :a OR B = :b OR C = :a AND D IN (:ds) AND E = ':a'", mapOf("a" to 1, "b" to "x", "ds" to listOf(7, 8)))

        assertEquals("SELECT * FROM T WHERE A = ? OR B = ? OR C = ? AND D IN (?, ?) AND E = ':a'", t.sql)
        assertEquals(listOf<Any?>(1, "x", 1, 7, 8), t.values)
    }

    @Test
    fun `A name that is not given, a value that is not used, and a question mark among names are refused`() {
        assertFailsWith<IllegalArgumentException> { SqlTemplate.named("WHERE A = :a", emptyMap()) }
        assertFailsWith<IllegalArgumentException> { SqlTemplate.named("WHERE A = :a", mapOf("a" to 1, "typo" to 2)) }
        assertFailsWith<IllegalArgumentException> { SqlTemplate.named("WHERE A = :a AND B = ?", mapOf("a" to 1)) }
    }

    @Test
    fun `A null is a value`() {
        val t = SqlTemplate.named("SET A = :a", mapOf("a" to null))

        assertEquals(listOf<Any?>(null), t.values)
    }
}
