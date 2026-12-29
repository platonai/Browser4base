package ai.platon.pulsar.ql.h2.udfs

import org.h2.value.ValueArray
import org.h2.value.ValueString
import org.junit.jupiter.api.DisplayName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@DisplayName("ArrayFunctions UDF group")
class ArrayFunctionsTest {

    private fun arrayOfStrings(vararg values: String): ValueArray {
        return ValueArray.get(values.map { ValueString.get(it) }.toTypedArray())
    }

    @Test
    @DisplayName("joinToString joins array elements with separator")
    fun testJoinToString() {
        val values = arrayOfStrings("a", "b", "c")
        assertEquals("a-b-c", ArrayFunctions.joinToString(values, "-"))
        assertEquals("", ArrayFunctions.joinToString(arrayOfStrings(), ","))
    }

    @Test
    @DisplayName("firstNotBlank skips blank entries and returns null when all blank")
    fun testFirstNotBlank() {
        val values = arrayOfStrings("  ", "", "value", "later")
        val first = ArrayFunctions.firstNotBlank(values)
        assertEquals("value", first?.string)
        assertNull(ArrayFunctions.firstNotBlank(arrayOfStrings(" ", "")))
        assertNull(ArrayFunctions.firstNotBlank(arrayOfStrings()))
    }

    @Test
    @DisplayName("firstNotEmpty skips empty entries and returns null when all empty")
    fun testFirstNotEmpty() {
        val values = arrayOfStrings("", " ", "value")
        val first = ArrayFunctions.firstNotEmpty(values)
        assertEquals(" ", first?.string)
        assertNull(ArrayFunctions.firstNotEmpty(arrayOfStrings("", "")))
        assertNull(ArrayFunctions.firstNotEmpty(arrayOfStrings()))
    }
}
