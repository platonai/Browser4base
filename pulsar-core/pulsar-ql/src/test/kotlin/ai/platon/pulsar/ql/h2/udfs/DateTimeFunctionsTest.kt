package ai.platon.pulsar.ql.h2.udfs

import org.junit.jupiter.api.DisplayName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@DisplayName("DateTimeFunctions UDF group")
class DateTimeFunctionsTest {

    @Test
    @DisplayName("firstDateTime formats ISO instant with requested pattern")
    fun testFirstDateTimeFormatsIsoInstant() {
        assertEquals("2024", DateTimeFunctions.firstDateTime("2024-01-02T03:04:05Z", "yyyy"))
        assertEquals("2024-01", DateTimeFunctions.firstDateTime("2024-01-02T03:04:05Z", "yyyy-MM"))
    }

    @Test
    @DisplayName("firstDateTime falls back to epoch for blank and invalid input")
    fun testFirstDateTimeFallback() {
        val fallback = DateTimeFunctions.firstDateTime(null, "yyyy")
        assertEquals("1970", fallback)
        assertEquals(fallback, DateTimeFunctions.firstDateTime("", "yyyy"))
        assertEquals(fallback, DateTimeFunctions.firstDateTime("   ", "yyyy"))
        assertEquals(fallback, DateTimeFunctions.firstDateTime("not-a-date", "yyyy"))
    }

    @Test
    @DisplayName("firstMysqlDateTime parses MySQL style datetime and falls back on failure")
    fun testFirstMysqlDateTime() {
        assertEquals("2024-01-02", DateTimeFunctions.firstMysqlDateTime("2024-01-02 03:04:05", "yyyy-MM-dd"))
        val fallback = DateTimeFunctions.firstMysqlDateTime(null, "yyyy")
        assertEquals("1970", fallback)
        assertEquals(fallback, DateTimeFunctions.firstMysqlDateTime("not-a-date", "yyyy"))
        assertTrue(DateTimeFunctions.firstMysqlDateTime("2024-01-02 03:04:05").isNotBlank())
        assertNotEquals(DateTimeFunctions.firstMysqlDateTime("2024-01-02 03:04:05"), fallback)
    }
}
