package ai.platon.pulsar.ql.h2.utils

import ai.platon.pulsar.ql.TestBase
import ai.platon.pulsar.ql.common.ResultSets
import org.h2.tools.SimpleResultSet
import org.h2.value.ValueInt
import org.junit.jupiter.api.DisplayName
import java.sql.Types
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@DisplayName("ResultSetUtils")
class ResultSetUtilsTest : TestBase() {

    private fun sampleResultSet(): SimpleResultSet {
        val rs = ResultSets.newSimpleResultSet()
        rs.addColumn("ID", Types.INTEGER, 10, 0)
        rs.addColumn("NAME", Types.VARCHAR, 0, 0)
        rs.addRow(1, "a")
        rs.addRow(2, "b")
        rs.addRow(3, "c")
        return rs
    }

    @Test
    @DisplayName("count variants count matching and remaining rows")
    fun testCount() {
        val rs = sampleResultSet()
        assertEquals(3, ResultSetUtils.count(rs))
        assertEquals(1, ResultSetUtils.count(rs) { it.getInt("ID") == 2 })

        rs.beforeFirst()
        assertEquals(3, ResultSetUtils.countRemaining(rs))
        assertEquals(0, ResultSetUtils.countRemaining(rs))
    }

    @Test
    @DisplayName("transpose returns empty result set for empty input")
    fun testTransposeEmpty() {
        val rs = ResultSets.newSimpleResultSet()
        rs.addColumn("C1", Types.ARRAY, 0, 0)
        val transposed = ResultSetUtils.transpose(rs)
        assertFalse(transposed.next())
    }

    @Test
    @DisplayName("transpose handles ragged arrays with null padding")
    fun testTransposeRaggedArrays() {
        val rs = ResultSets.newSimpleResultSet()
        rs.addColumn("C1", Types.ARRAY, 0, 0)
        rs.addColumn("C2", Types.ARRAY, 0, 0)
        val c1 = arrayOf(ValueInt.get(1), ValueInt.get(2), ValueInt.get(3))
        val c2 = arrayOf(ValueInt.get(10), ValueInt.get(20))
        rs.addRow(c1, c2)

        val transposed = ResultSetUtils.transpose(rs)
        assertTrue(transposed.next())
        assertEquals("1", transposed.getString("C1"))
        assertEquals("10", transposed.getString("C2"))
        assertTrue(transposed.next())
        assertEquals("2", transposed.getString("C1"))
        assertEquals("20", transposed.getString("C2"))
        assertTrue(transposed.next())
        assertEquals("3", transposed.getString("C1"))
        assertNull(transposed.getString("C2"))
        assertFalse(transposed.next())
    }

    @Test
    @DisplayName("copyResultSet copies columns, typed values and respects maxRows")
    fun testCopyResultSet() {
        val rs = ResultSets.newSimpleResultSet()
        rs.addColumn("OK", Types.BOOLEAN, 1, 0)
        rs.addColumn("SCORE", Types.FLOAT, 0, 0)
        rs.addColumn("COUNT", Types.INTEGER, 10, 0)
        rs.addColumn("NAME", Types.VARCHAR, 0, 0)
        rs.addRow(true, 1.5f, 7, "alice")
        rs.addRow(false, 2.5f, 8, "bob")

        val copy = ResultSetUtils.copyResultSet(rs, maxRows = 1)
        assertEquals(listOf("OK", "SCORE", "COUNT", "NAME"), ResultSetUtils.getColumnNames(copy))
        assertTrue(copy.next())
        assertTrue(copy.getBoolean("OK"))
        assertEquals(1.5f, copy.getFloat("SCORE"))
        assertEquals(7, copy.getInt("COUNT"))
        assertEquals("alice", copy.getString("NAME"))
        assertFalse(copy.next())
    }

    @Test
    @DisplayName("entity and json conversion of result sets")
    fun testEntitiesAndJson() {
        val rs = ResultSets.newSimpleResultSet()
        rs.addColumn("ID", Types.INTEGER, 10, 0)
        rs.addColumn("NAME", Types.VARCHAR, 0, 0)
        rs.addRow(1, "alice")

        val entities = ResultSetUtils.getEntitiesFromResultSet(rs)
        assertEquals(1, entities.size)
        assertEquals(1, entities[0]["id"])
        assertEquals("alice", entities[0]["name"])

        val destination = mutableListOf<Map<String, Any?>>()
        assertSame(destination, ResultSetUtils.getEntitiesFromResultSetTo(rs, destination))
        assertEquals(entities, destination)
        assertEquals(entities, ResultSetUtils.getTextEntitiesFromResultSet(rs))

        val json = ResultSetUtils.toJson(rs)
        assertTrue(json.contains("\"id\":1"))
        assertTrue(json.contains("\"name\":\"alice\""))
        assertTrue(ResultSetUtils.toJson(rs, prettyPrinting = true).contains("\n"))

        val all = ResultSetUtils.getEntitiesFromResultSets(listOf(rs))
        assertEquals(1, all.size)
        assertEquals(2, all[0]["columnCount"])

        val jsonAll = ResultSetUtils.toJson(listOf(rs), prettyPrinting = true)
        assertTrue(jsonAll.contains("columnCount"))
        assertTrue(jsonAll.contains("alice"))
    }

    @Test
    @DisplayName("extractUrlFromFromClause extracts quoted urls from FROM clauses")
    fun testExtractUrlFromFromClause() {
        assertEquals(
            "https://jd.com/",
            ResultSetUtils.extractUrlFromFromClause(
                "select dom_first_text(dom, '#container') from load_and_select('https://jd.com/', ':root body')"
            )
        )
        assertEquals(
            "http://example.com/a",
            ResultSetUtils.extractUrlFromFromClause("SELECT * FROM foo(\"http://example.com/a\")")
        )
        assertEquals(
            "https://example.com/a'b",
            ResultSetUtils.extractUrlFromFromClause("SELECT * FROM foo('https://example.com/a\\'b')")
        )
        assertNull(ResultSetUtils.extractUrlFromFromClause("SELECT 1"))
        assertNull(ResultSetUtils.extractUrlFromFromClause("SELECT * FROM foo"))
        assertNull(ResultSetUtils.extractUrlFromFromClause("SELECT * FROM foo(1)"))
        assertNull(ResultSetUtils.extractUrlFromFromClause("SELECT * FROM foo('ftp://example.com/a')"))
        assertNull(ResultSetUtils.extractUrlFromFromClause("SELECT * FROM foo('https://example.com/a"))
    }

    @Test
    @DisplayName("joinSimpleTables joins tables by URL column and drops all-null rows")
    fun testJoinSimpleTables() {
        context.run { conn ->
            conn.createStatement().use { stat ->
                stat.execute("DROP TABLE IF EXISTS rs_utils_t1")
                stat.execute("DROP TABLE IF EXISTS rs_utils_t2")
                stat.execute("DROP TABLE IF EXISTS rs_utils_t3")
                stat.execute("CREATE TABLE rs_utils_t1(url VARCHAR(100), a VARCHAR(100))")
                stat.execute("CREATE TABLE rs_utils_t2(url VARCHAR(100), b VARCHAR(100))")
                stat.execute("CREATE TABLE rs_utils_t3(url VARCHAR(100), c VARCHAR(100))")
                stat.execute("INSERT INTO rs_utils_t1 VALUES('u1', 'a1'), ('u2', 'a2')")
                stat.execute("INSERT INTO rs_utils_t2 VALUES('u1', 'b1'), ('u2', 'b2')")
                stat.execute("INSERT INTO rs_utils_t3 VALUES('null', 'null')")

                val empty = ResultSetUtils.joinSimpleTables(emptyList(), stat)
                assertFalse(empty.next())

                val joined = ResultSetUtils.joinSimpleTables(
                    listOf("rs_utils_t1", "rs_utils_t2", "rs_utils_t3"), stat
                )
                assertTrue(joined.next())
                assertEquals("u1", joined.getString("C0"))
                assertEquals("a1", joined.getString("C1"))
                assertEquals("u1", joined.getString("C2"))
                assertEquals("b1", joined.getString("C3"))
                assertTrue(joined.next())
                assertEquals("u2", joined.getString("C0"))
                assertEquals("a2", joined.getString("C1"))
                assertEquals("u2", joined.getString("C2"))
                assertEquals("b2", joined.getString("C3"))
                assertFalse(joined.next())

                stat.execute("DROP TABLE IF EXISTS rs_utils_t1")
                stat.execute("DROP TABLE IF EXISTS rs_utils_t2")
                stat.execute("DROP TABLE IF EXISTS rs_utils_t3")
            }
        }
    }
}
