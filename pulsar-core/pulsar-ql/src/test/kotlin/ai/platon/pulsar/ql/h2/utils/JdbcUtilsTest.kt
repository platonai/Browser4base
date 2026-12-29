package ai.platon.pulsar.ql.h2.utils

import ai.platon.pulsar.ql.TestBase
import ai.platon.pulsar.ql.common.ResultSets
import org.h2.tools.SimpleResultSet
import org.junit.jupiter.api.DisplayName
import java.sql.Types
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@DisplayName("JdbcUtils")
class JdbcUtilsTest : TestBase() {

    private fun sourceResultSet(vararg rows: Array<Any?>): SimpleResultSet {
        val rs = ResultSets.newSimpleResultSet()
        rs.addColumn("ID", Types.INTEGER, 10, 0)
        rs.addColumn("OK", Types.BOOLEAN, 1, 0)
        rs.addColumn("SCORE", Types.FLOAT, 0, 0)
        rs.addColumn("NAME", Types.VARCHAR, 0, 0)
        rows.forEach { rs.addRow(*it) }
        return rs
    }

    private fun row(id: Int, ok: Boolean, score: Float, name: String?): Array<Any?> {
        return arrayOf(id, ok, score, name)
    }

    @Test
    @DisplayName("executeInsert inserts typed rows and cleans non-printable names")
    fun testExecuteInsert() {
        context.run { conn ->
            conn.createStatement().use { stat ->
                stat.execute("DROP TABLE IF EXISTS jdbc_utils_sink")
                stat.execute("CREATE TABLE jdbc_utils_sink(id INT, ok BOOLEAN, score FLOAT, name VARCHAR)")
            }

            try {
                val source = sourceResultSet(
                    row(1, true, 1.5f, "hello\t world"),
                    row(2, false, 2.5f, null)
                )
                assertEquals(2, JdbcUtils.executeInsert(source, conn, "jdbc_utils_sink"))

                conn.createStatement().use { stat ->
                    stat.executeQuery("SELECT id, ok, score, name FROM jdbc_utils_sink ORDER BY id").use { rs ->
                        assertTrue(rs.next())
                        assertEquals(1, rs.getInt("id"))
                        assertTrue(rs.getBoolean("ok"))
                        assertEquals(1.5f, rs.getFloat("score"))
                        assertEquals("hello world", rs.getString("name"))

                        assertTrue(rs.next())
                        assertEquals(2, rs.getInt("id"))
                        assertFalse(rs.getBoolean("ok"))
                        assertEquals(2.5f, rs.getFloat("score"))
                        assertEquals("", rs.getString("name"))
                        assertFalse(rs.next())
                    }
                }

                // dryRun logs the insert but neither executes nor returns affected rows
                val dryRunSource = sourceResultSet(row(3, true, 3.5f, "dry"))
                assertEquals(0, JdbcUtils.executeInsert(dryRunSource, conn, "jdbc_utils_sink", dryRun = true))
                assertEquals(2, countRows(conn, "jdbc_utils_sink"))
            } finally {
                conn.autoCommit = true
            }
        }
    }

    @Test
    @DisplayName("executeBatchInsert batches multiple result sets")
    fun testExecuteBatchInsert() {
        context.run { conn ->
            conn.createStatement().use { stat ->
                stat.execute("DROP TABLE IF EXISTS jdbc_utils_batch_sink")
                stat.execute("CREATE TABLE jdbc_utils_batch_sink(id INT, ok BOOLEAN, score FLOAT, name VARCHAR)")
            }

            try {
                assertEquals(0, JdbcUtils.executeBatchInsert(emptyList(), conn, "jdbc_utils_batch_sink"))

                val first = sourceResultSet(
                    row(1, true, 1.0f, "a"),
                    row(2, false, 2.0f, "b")
                )
                val second = sourceResultSet(row(3, true, 3.0f, "c"))
                assertEquals(3, JdbcUtils.executeBatchInsert(listOf(first, second), conn, "jdbc_utils_batch_sink"))
                assertEquals(3, countRows(conn, "jdbc_utils_batch_sink"))

                val dryRun = sourceResultSet(row(4, true, 4.0f, "d"))
                assertEquals(0, JdbcUtils.executeBatchInsert(listOf(dryRun), conn, "jdbc_utils_batch_sink", dryRun = true))
                assertEquals(3, countRows(conn, "jdbc_utils_batch_sink"))
            } finally {
                conn.autoCommit = true
            }
        }
    }

    private fun countRows(conn: java.sql.Connection, table: String): Int {
        conn.createStatement().use { stat ->
            stat.executeQuery("SELECT COUNT(*) FROM $table").use { rs ->
                assertTrue(rs.next())
                return rs.getInt(1)
            }
        }
    }
}
