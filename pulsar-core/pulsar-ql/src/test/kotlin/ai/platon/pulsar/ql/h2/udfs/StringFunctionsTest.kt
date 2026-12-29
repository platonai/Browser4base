package ai.platon.pulsar.ql.h2.udfs

import org.junit.jupiter.api.DisplayName
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@DisplayName("StringFunctions UDF group")
class StringFunctionsTest {

    @Test
    @DisplayName("null-safe predicates handle null and empty input")
    fun testNullSafePredicates() {
        assertFalse(StringFunctions.isAlpha(null))
        assertTrue(StringFunctions.isAlpha("abc"))
        assertFalse(StringFunctions.isAlpha("ab1"))
        assertFalse(StringFunctions.isNumeric(null))
        assertTrue(StringFunctions.isNumeric("12345"))
        assertFalse(StringFunctions.isNumeric("12a"))
        assertFalse(StringFunctions.isWhitespace(null))
        assertTrue(StringFunctions.isWhitespace(" \t"))
        assertTrue(StringFunctions.isEmpty(null))
        assertTrue(StringFunctions.isEmpty(""))
        assertFalse(StringFunctions.isEmpty("a"))
        assertTrue(StringFunctions.isNotEmpty("a"))
        assertTrue(StringFunctions.isBlank(null))
        assertTrue(StringFunctions.isBlank(" \t"))
        assertTrue(StringFunctions.isNotBlank("a"))
        assertFalse(StringFunctions.isNotBlank(" "))
        assertTrue(StringFunctions.isAnyEmpty(arrayOf("a", "")))
        assertTrue(StringFunctions.isNoneEmpty(arrayOf("a", "b")))
        assertTrue(StringFunctions.isAnyBlank(arrayOf("a", " ")))
        assertTrue(StringFunctions.isNoneBlank(arrayOf("a", "b")))
        assertTrue(StringFunctions.isAlphaSpace("ab c"))
        assertTrue(StringFunctions.isAlphanumeric("ab1"))
        assertTrue(StringFunctions.isAlphanumericSpace("ab 1"))
        assertTrue(StringFunctions.isAsciiPrintable("abc"))
        assertFalse(StringFunctions.isAsciiPrintable("é"))
        assertTrue(StringFunctions.isNumericSpace("1 2"))
        assertTrue(StringFunctions.isAllLowerCase("abc"))
        assertFalse(StringFunctions.isAllLowerCase("aBc"))
        assertTrue(StringFunctions.isAllUpperCase("ABC"))
    }

    @Test
    @DisplayName("trim and strip variants")
    fun testTrimAndStrip() {
        assertNull(StringFunctions.trim(null))
        assertEquals("a b", StringFunctions.trim("  a b  "))
        assertEquals("a", StringFunctions.strip("  a  "))
        assertEquals("a", StringFunctions.strip("xxaxx", "x"))
        assertNull(StringFunctions.trimToNull("   "))
        assertEquals("", StringFunctions.trimToEmpty(null))
        assertNull(StringFunctions.stripToNull("   "))
        assertEquals("", StringFunctions.stripToEmpty(null))
        assertEquals("a  ", StringFunctions.stripStart("xxa  ", "x"))
        assertEquals("  a", StringFunctions.stripEnd("  axx", "x"))
        assertContentEquals(arrayOf("a", "b"), StringFunctions.stripAll(arrayOf(" a ", " b ")))
        assertContentEquals(arrayOf("a", "b"), StringFunctions.stripAll(arrayOf("xa", "xb"), "x"))
        assertEquals("e", StringFunctions.stripAccents("é"))
    }

    @Test
    @DisplayName("case conversion and reverse helpers")
    fun testCaseAndReverse() {
        assertEquals("Hello", StringFunctions.capitalize("hello"))
        assertEquals("hello", StringFunctions.uncapitalize("Hello"))
        assertEquals("AbC", StringFunctions.swapCase("aBc"))
        assertEquals("ABC", StringFunctions.upperCase("abc"))
        assertEquals("ABC", StringFunctions.upperCase("abc", Locale.ROOT))
        assertEquals("abc", StringFunctions.lowerCase("ABC"))
        assertEquals("abc", StringFunctions.lowerCase("ABC", Locale.ROOT))
        assertEquals("cba", StringFunctions.reverse("abc"))
        assertEquals("c,b,a", StringFunctions.reverseDelimited("a,b,c", ','))
        assertNull(StringFunctions.reverse(null))
    }

    @Test
    @DisplayName("substring, indexing and search helpers")
    fun testSubstringAndSearch() {
        assertEquals(0, StringFunctions.length(null))
        assertEquals(3, StringFunctions.length("abc"))
        assertEquals("cde", StringFunctions.mid("abcdef", 2, 3))
        assertEquals("cdef", StringFunctions.substring("abcdef", 2))
        assertEquals("cde", StringFunctions.substring("abcdef", 2, 5))
        assertEquals("abc", StringFunctions.left("abcdef", 3))
        assertEquals("def", StringFunctions.right("abcdef", 3))
        assertTrue(StringFunctions.contains22("abc", 'b'.code))
        assertFalse(StringFunctions.contains22("abc", 'z'.code))
        assertEquals("d", StringFunctions.difference("abc", "abd"))
        assertTrue(StringFunctions.containsWhitespace("a b"))
        assertEquals(2, StringFunctions.indexOfAny("abc", "cz"))
        assertTrue(StringFunctions.containsAny("abc", "xyc"))
        assertEquals(3, StringFunctions.indexOfAnyBut("abac", "ab"))
        assertTrue(StringFunctions.containsOnly("aaa", "a"))
        assertFalse(StringFunctions.containsOnly("abc", "a"))
        assertTrue(StringFunctions.containsNone("abc", "xyz"))
        assertEquals("a", StringFunctions.substringBefore("a=1=2", "="))
        assertEquals("1=2", StringFunctions.substringAfter("a=1=2", "="))
        assertEquals("a=1", StringFunctions.substringBeforeLast("a=1=2", "="))
        assertEquals("2", StringFunctions.substringAfterLast("a=1=2", "="))
        assertEquals("b", StringFunctions.substringBetween("a-b-c", "-"))
        assertEquals("abc", StringFunctions.substringBetween("[abc]", "[", "]"))
        assertContentEquals(arrayOf("1", "2"), StringFunctions.substringsBetween("a[1]b[2]c", "[", "]"))
        assertEquals(3, StringFunctions.ordinalIndexOf("a-b-c", "-", 2))
        assertEquals(1, StringFunctions.lastOrdinalIndexOf("a-b-c", "-", 2))
        assertEquals(1, StringFunctions.countMatches("aaa", "aa"))
    }

    @Test
    @DisplayName("split and join helpers")
    fun testSplitAndJoin() {
        assertContentEquals(arrayOf("a", "b", "c"), StringFunctions.split("a,b,c", ","))
        assertContentEquals(arrayOf("a", "b", "c"), StringFunctions.split("a,b,c", ","))
        assertContentEquals(arrayOf("a", "b,c"), StringFunctions.split("a,b,c", ",", 2))
        assertContentEquals(arrayOf("a", ",", "b"), StringFunctions.split(" a , b "))
        assertContentEquals(arrayOf("a", "b"), StringFunctions.split22("a,b", ','))
        assertContentEquals(arrayOf("a", "b", "c"), StringFunctions.splitPreserveAllTokens("a b c"))
        assertContentEquals(arrayOf("a", "", "b"), StringFunctions.splitPreserveAllTokens("a,,b", ","))
        assertContentEquals(arrayOf("a", "", "b"), StringFunctions.splitPreserveAllTokens2("a,,b", ','))
        assertContentEquals(arrayOf("a", "b,c"), StringFunctions.splitPreserveAllTokens("a,b,c", ",", 2))
        assertContentEquals(arrayOf("a", "b", "c"), StringFunctions.splitByWholeSeparator("a--b--c", "--"))
        assertContentEquals(arrayOf("a", "b--c"), StringFunctions.splitByWholeSeparator("a--b--c", "--", 2))
        assertContentEquals(arrayOf("a", "b", "c"), StringFunctions.splitByWholeSeparatorPreserveAllTokens("a--b--c", "--"))
        assertContentEquals(arrayOf("a", "b-c"), StringFunctions.splitByWholeSeparatorPreserveAllTokens("a-b-c", "-", 2))
        assertContentEquals(arrayOf("abc", "123"), StringFunctions.splitByCharacterType("abc123"))
        assertContentEquals(arrayOf("this", "Is", "Camel"), StringFunctions.splitByCharacterTypeCamelCase("thisIsCamel"))
        assertEquals("ab", StringFunctions.join(arrayOf("a", "b")))
        assertEquals("a-b", StringFunctions.join(arrayOf("a", "b"), "-"))
    }

    @Test
    @DisplayName("padding, repeat and abbreviation helpers")
    fun testPaddingAndAbbreviation() {
        assertEquals("ab-ab", StringFunctions.repeat("ab", "-", 2))
        assertEquals("abab", StringFunctions.repeat("ab", 2))
        assertEquals("axx", StringFunctions.rightPad2("a", 3, 'x'))
        assertEquals("a  ", StringFunctions.rightPad("a", 3))
        assertEquals("axy", StringFunctions.rightPad("a", 3, "xy"))
        assertEquals("xxa", StringFunctions.leftPad2("a", 3, 'x'))
        assertEquals("  a", StringFunctions.leftPad("a", 3))
        assertEquals("xya", StringFunctions.leftPad("a", 3, "xy"))
        assertEquals(" a ", StringFunctions.center("a", 3))
        assertEquals("xax", StringFunctions.center2("a", 3, 'x'))
        assertEquals("xax", StringFunctions.center("a", 3, "xy"))
        assertEquals("ab...", StringFunctions.abbreviate("abcdefghij", 5))
        assertEquals("abc...ij", StringFunctions.abbreviateMiddle("abcdefghij", "...", 8))
    }

    @Test
    @DisplayName("replace, remove and whitespace cleanup helpers")
    fun testReplaceAndRemove() {
        assertEquals("abc", StringFunctions.deleteWhitespace(" a b\tc "))
        assertEquals("1-2", StringFunctions.replaceEach("a-b", arrayOf("a", "b"), arrayOf("1", "2")))
        assertEquals("1-2", StringFunctions.replaceEachRepeatedly("a-b", arrayOf("a", "b"), arrayOf("1", "2")))
        assertEquals("axc", StringFunctions.replaceChars2("abc", 'b', 'x'))
        assertEquals("xbz", StringFunctions.replaceChars("abc", "ac", "xz"))
        assertEquals("abXXef", StringFunctions.overlay("abcdef", "XX", 2, 4))
        assertEquals("abc", StringFunctions.chomp("abc\r\n"))
        assertEquals("ab", StringFunctions.chop("abc"))
    }

    @Test
    @DisplayName("defaults, differences and number extraction")
    fun testDefaultsAndNumbers() {
        assertEquals("", StringFunctions.defaultString(null))
        assertEquals("x", StringFunctions.defaultIfBlank(" ", "x"))
        assertEquals("x", StringFunctions.defaultIfEmpty("", "x"))
        assertEquals(3, StringFunctions.indexOfDifference(arrayOf("abcdef", "abcxyz")))
        assertEquals(-1, StringFunctions.indexOfDifference("abc", "abc"))
        assertEquals("inters", StringFunctions.getCommonPrefix(arrayOf("interspecies", "interstellar", "interstate")))
        assertEquals("a b", StringFunctions.normalizeSpace("  a   b  "))
        assertEquals("你好", StringFunctions.toEncodedString("你好".toByteArray(Charsets.UTF_8), "UTF-8"))
        assertEquals(1234, StringFunctions.firstInteger("item 1,234 pcs", -1))
        assertEquals(-1, StringFunctions.firstInteger("no digits", -1))
        assertEquals(12.5f, StringFunctions.firstFloat("price 12.5 USD", -1f))
        assertEquals(-1f, StringFunctions.getFirstFloatNumber("no number", -1f))
    }
}
