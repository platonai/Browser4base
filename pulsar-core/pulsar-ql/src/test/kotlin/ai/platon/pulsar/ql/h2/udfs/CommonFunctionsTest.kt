package ai.platon.pulsar.ql.h2.udfs

import ai.platon.pulsar.ql.common.ResultSets
import ai.platon.pulsar.ql.common.types.ValueStringJSON
import org.h2.value.ValueArray
import org.h2.value.ValueFloat
import org.h2.value.ValueInt
import org.h2.value.ValueString
import org.junit.jupiter.api.DisplayName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@DisplayName("CommonFunctions UDF group")
class CommonFunctionsTest {

    @Test
    @DisplayName("string helpers: isNumeric, regex extraction and string conversion")
    fun testStringHelpers() {
        assertTrue(CommonFunctions.isNumeric("123"))
        assertFalse(CommonFunctions.isNumeric("12a"))
        assertEquals("123", CommonFunctions.re1("Price: 123 USD", "(\\d+)"))
        assertEquals("1", CommonFunctions.re1("a1b2", "(\\w)(\\d)", 2))
        val pair = CommonFunctions.re2("price=100", "(\\w+)=(\\d+)")
        assertEquals(listOf("price", "100"), pair.list.map { it.string })
        val customPair = CommonFunctions.re2("key:value", "(\\w+):(\\w+)", 1, 2)
        assertEquals(listOf("key", "value"), customPair.list.map { it.string })
        assertEquals("42", CommonFunctions.getString(ValueInt.get(42)))
        assertEquals("example.com", CommonFunctions.getTopPrivateDomain("https://www.example.com/"))
    }

    @Test
    @DisplayName("array helpers: makeArray, makeArrayN, min/max and emptiness")
    fun testArrayHelpers() {
        val array = CommonFunctions.makeArray(ValueInt.get(1), ValueInt.get(2), ValueInt.get(3))
        assertEquals(3, array.list.size)
        assertEquals(listOf("1", "2", "3"), array.list.map { it.string })

        val repeated = CommonFunctions.makeArrayN(ValueInt.get(7), 3)
        assertEquals(listOf("7", "7", "7"), repeated.list.map { it.string })

        val mixed = ValueArray.get(arrayOf(ValueInt.get(3), ValueString.get("x"), ValueInt.get(1)))
        assertEquals(1, CommonFunctions.intArrayMin(mixed).int)
        assertEquals(3, CommonFunctions.intArrayMax(mixed).int)
        assertNull(CommonFunctions.intArrayMin(ValueArray.get(arrayOf(ValueString.get("x")))).string)

        val floats = ValueArray.get(arrayOf(ValueFloat.get(1.5f), ValueInt.get(9), ValueFloat.get(0.5f)))
        assertEquals(0.5f, CommonFunctions.floatArrayMin(floats).float)
        assertEquals(1.5f, CommonFunctions.floatArrayMax(floats).float)
        assertNull(CommonFunctions.floatArrayMax(ValueArray.get(arrayOf(ValueInt.get(1)))).string)

        assertTrue(CommonFunctions.isEmpty(ValueArray.get(emptyArray())))
        assertFalse(CommonFunctions.isEmpty(array))
        assertTrue(CommonFunctions.isNotEmpty(array))
        assertFalse(CommonFunctions.isNotEmpty(ValueArray.get(emptyArray())))
    }

    @Test
    @DisplayName("toJson converts two-column result sets")
    fun testToJson() {
        val rs = ResultSets.newSimpleResultSet("NAME", "PRICE")
        rs.addRow("'apple'", "'1'")
        rs.addRow("banana", "2")
        assertEquals("{\"apple\":\"1\",\"banana\":\"2\"}", CommonFunctions.toJson(rs))

        val singleColumn = ResultSets.newSimpleResultSet("NAME")
        singleColumn.addRow("a")
        assertEquals("{}", CommonFunctions.toJson(singleColumn))
    }

    @Test
    @DisplayName("JSON value helpers")
    fun testJsonValueHelpers() {
        val empty = CommonFunctions.makeValueStringJSON()
        assertEquals("{}", empty.string)

        val json = CommonFunctions.makeValueStringJSON("{\"a\":1}", "java.util.HashMap")
        assertIs<ValueStringJSON>(json)
        assertEquals("{\"a\":1}", json.string)
        assertEquals("java.util.HashMap", json.targetClassName)
    }

    @Test
    @DisplayName("formatTimestamp formats epoch millis with pattern and ignores invalid input")
    fun testFormatTimestamp() {
        assertEquals("2023", CommonFunctions.formatTimestamp("1700000000000", "yyyy"))
        val invalid = CommonFunctions.formatTimestamp("not-a-number", "yyyy-MM-dd HH:mm:ss")
        assertEquals(19, invalid.length)
    }
}
