package ai.platon.pulsar.ql

import ai.platon.pulsar.common.printlnPro
import ai.platon.pulsar.ql.context.AbstractSQLContext
import java.sql.ResultSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Index tests.
 */
class TestSQLFeatures : TestBase() {

    private fun readRows(rs: ResultSet): List<List<String?>> {
        val rows = mutableListOf<List<String?>>()
        rs.beforeFirst()
        while (rs.next()) {
            rows.add((1..rs.metaData.columnCount).map { rs.getString(it) })
        }
        return rows
    }

    @Test
    fun testStringConcat() {
        // There different behavior in different DBs
        val rs = query("SELECT NULL||'A'")
        assertEquals(listOf(listOf<String?>(null)), readRows(rs))
    }

    @Test
    fun testExplode() {
        val exploded = query("SELECT * FROM explode(make_array('A','B','C'))")
        assertEquals(listOf("A", "B", "C"), readRows(exploded).map { it[0] })
        assertTrue(readRows(query("SELECT * FROM explode(make_array())")).isEmpty())
        assertTrue(readRows(query("SELECT * FROM explode()")).isEmpty())

        val posexploded = query("SELECT * FROM posexplode(make_array('A','B','C'))")
        assertEquals(
            listOf(listOf("1", "A"), listOf("2", "B"), listOf("3", "C")),
            readRows(posexploded)
        )
    }

    @Test
    fun testArray() {
        execute("SET @r=make_array(1, 2, 3)")
        val first = query("SELECT @r")
        assertTrue(first.next())
        assertTrue(first.getString(1)!!.contains("1"))

        execute("SET @r=make_array('a', 'b', 1 + 3)")
        val second = query("SELECT @r")
        assertTrue(second.next())
        assertTrue(second.getString(1)!!.contains("4"))

        assertEquals(listOf(listOf("9")), readRows(query("SELECT LENGTH(@r)")))
        assertEquals(listOf(listOf("3")), readRows(query("SELECT ARRAY_LENGTH(@r)")))
    }

    @Test
    fun testMap() {
        execute("SET @r=map('a', 1, 'b', 2, 'c', 3)")
        val mapRs = query("SELECT map('a', 1, 'b', 2, 'c', 3)")
        assertTrue(mapRs.next())
        assertTrue(mapRs.getString(1)!!.contains("a"))
        assertEquals(
            listOf(listOf("{\"a\":\"1\",\"b\":\"2\",\"c\":\"3\"}")),
            readRows(query("SELECT to_json(map('a', 1, 'b', 2, 'c', 3))"))
        )
    }

    @Test
    fun testGroupConcat() {
        execute("drop TABLE if exists test")
        execute("CREATE TABLE test(id INT, name VARCHAR)")
        execute(("INSERT INTO test VALUES (2, 'a'), (1, 'a'), (3, 'b');" + " INSERT INTO test VALUES (4, 'e'), (5, 'f'), (10, 'g')"))
        assertEquals(
            listOf(listOf("a,a,b,e,f,g")),
            readRows(query("SELECT GROUP_CONCAT(name) FROM test"))
        )
    }

    @Test
    fun testGroupInline() {
        execute("drop TABLE if exists test")
        execute("CREATE TABLE test(id INT, name VARCHAR)")
        execute(("INSERT INTO test VALUES (2, 'a'), (1, 'a'), (3, 'b');" + " INSERT INTO test VALUES (4, 'e'), (5, 'f'), (10, 'g')"))
        execute("SET @R=(SELECT GROUP_COLLECT(name) FROM test)")
        val rs = query("SELECT * FROM POSEXPLODE(@R)")
        assertEquals(
            listOf(listOf("1", "a"), listOf("2", "a"), listOf("3", "b"),
                listOf("4", "e"), listOf("5", "f"), listOf("6", "g")),
            readRows(rs)
        )
    }

    @Test
    fun testVariable() {
        execute("drop TABLE if exists test")
        execute("CREATE TABLE test(number INT, name VARCHAR)")
        execute(("INSERT INTO test VALUES (2, 'a'), (1, 'a'), (3, 'b');" + " INSERT INTO test VALUES (4, 'e'), (5, 'f'), (10, 'g')"))
        execute("SET @r = (SELECT * FROM test ORDER BY number LIMIT 1)")
        val rs = query("SELECT @r")
        val rows = readRows(rs)
        assertEquals(1, rows.size)
        assertEquals(1, rows[0].size)
        assertTrue(rows[0][0]!!.contains("1"))
        assertTrue(rows[0][0]!!.contains("a"))
    }

    @Test
    fun testMultipleStatement() {
        val sql = "SELECT A, B, C" +
                " FROM TABLE(" +
                "     A INT=(1, 2, 3, 4, 5, 6)," +
                "     B VARCHAR=('apple', 'orange', 'banana', 'bluebarry', 'guava', 'lemon')," +
                "     C DECIMAL=(5.2, 4.9, 2.3, 3.5, 4.1, 4.6)" +
                " ) t;" +
                " SELECT a, b FROM table(a INT=(7, 8, 9), b VARCHAR=('John', 'Lucy', 'Vince')) WHERE b LIKE '%u%'" +
                ""

        val connection = (context as AbstractSQLContext).randomConnection
        val state = connection.createStatement()
        val rs = state.executeQuery(sql)

        val rows = mutableListOf<Pair<String, String>>()
        while (rs.next()) {
            print(rs.getString(1) + " " + rs.getString(2))
            printlnPro()
            rows.add(rs.getString(1) to rs.getString(2))
        }
        assertEquals(
            listOf("1" to "apple", "2" to "orange", "3" to "banana",
                "4" to "bluebarry", "5" to "guava", "6" to "lemon"),
            rows
        )

        if (state.moreResults) {
            printlnPro("moreResults")
            val nextRows = mutableListOf<Pair<String, String>>()
            while (rs.next()) {
                print(rs.getString(1) + " " + rs.getString(2))
                printlnPro()
                nextRows.add(rs.getString(1) to rs.getString(2))
            }
            assertEquals(listOf("7" to "John", "8" to "Lucy"), nextRows)
        }

        rs.close()
        state.close()
    }

    @Test
    fun testSpecialCharsInIdentifier() {
        // stat.execute("set enable_external=sigma");
        execute("create table `http://item.jd.com/19283721.html`(h1 varchar, `#jd-price` decimal)")
        execute("CREATE INDEX ON `http://item.jd.com/19283721.html`(h1)")
        execute("CREATE INDEX ON `http://item.jd.com/19283721.html`(`#jd-price`)")
        execute(
                "INSERT INTO `http://item.jd.com/19283721.html`" +
                        " VALUES('iphone', '6575'), ('lephone', '3998'), ('huawei phone', '2889');" +
                        " INSERT INTO `http://item.jd.com/19283721.html` " +
                        " VALUES('e', 200.1), ('f', 99.8), ('old huawei phone', 1000)")
        val rs = query(
                ("SELECT h1, `#jd-price` AS price" +
                        " FROM `http://item.jd.com/19283721.html`" +
                        " WHERE h1 LIKE '%phone%' AND `#jd-price` > 2000 ORDER BY `#jd-price` DESC")
        )
        val rows = mutableListOf<Pair<String, Double>>()
        rs.beforeFirst()
        while (rs.next()) {
            rows.add(rs.getString(1) to rs.getDouble(2))
        }
        assertEquals(
            listOf("iphone" to 6575.0, "lephone" to 3998.0, "huawei phone" to 2889.0),
            rows
        )
    }

    @Test
    fun testSimpleIndex() {
        execute("drop TABLE if exists test")
        execute("CREATE TABLE test(number INT, name VARCHAR)")
        execute(("INSERT INTO test VALUES (2, 'a'), (1, 'a'), (3, 'b');" + " INSERT INTO test VALUES (4, 'e'), (5, 'f'), (10, 'g')"))
        execute("CREATE INDEX ON test(name)")

        execute("CREATE TABLE test2(number INT, name VARCHAR)")
        execute(("INSERT INTO test2 VALUES (12, 'ax'), (11, 'az'), (13, 'ay');" + " INSERT INTO test2 VALUES (14, 'bx'), (25, 'by'), (100, 'bz')"))
        execute("CREATE INDEX ON test2(name)")

        assertEquals(
            listOf(listOf("1", "a"), listOf("2", "a")),
            readRows(query("SELECT number, name AS n FROM test WHERE name LIKE '%a%' ORDER BY number;"))
        )
        assertEquals(
            listOf(listOf("1", "3"), listOf("2", "3")),
            readRows(query("SELECT x/3 AS a, count(*) c FROM system_range(1, 10) GROUP BY a HAVING c>2"))
        )
    }

    @Test
    fun testBuiltInFunctionTable() {
        assertEquals(
            listOf(listOf("1", "x"), listOf("2", "y")),
            readRows(query("SELECT a,b FROM table(a INT=(1, 2, 3, 4), b CHAR=('x', 'y', 'w', 'z')) WHERE a>0 AND b IN ('x', 'y')"))
        )
    }
}
