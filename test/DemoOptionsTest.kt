import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DemoOptionsTest {
    @Test
    fun defaultsReproduceTheOneThirdExample() {
        val options = DemoOptions.parse(emptyArray())

        assertEquals(listOf("A", "B", "C"), options.symbols)
        assertEquals(listOf(1, 1, 1), options.weights)
        assertNull(options.probabilities)
        assertEquals(DemoOptions.DEFAULT_LENGTH, options.length)
        assertEquals(DemoOptions.DEFAULT_SEED, options.seed)
        assertNull(options.text)
        assertEquals(SymbolModel.DEFAULT_TOTAL, options.total)
        assertFalse(options.help)
    }

    @Test
    fun parsesEveryOption() {
        val options = DemoOptions.parse(
            arrayOf(
                "--symbols", "a,b,c,d",
                "--probabilities", "0.4,0.3,0.2,0.1",
                "--length", "1234",
                "--seed", "99",
                "--total", "1024",
            ),
        )

        assertEquals(listOf("a", "b", "c", "d"), options.symbols)
        assertNull(options.weights)
        assertEquals(listOf(0.4, 0.3, 0.2, 0.1), options.probabilities)
        assertEquals(1234, options.length)
        assertEquals(99L, options.seed)
        assertEquals(1024, options.total)
    }

    @Test
    fun supportsTheEqualsSyntax() {
        val options = DemoOptions.parse(arrayOf("--symbols=0,1", "--weights=9,1", "--length=5"))

        assertEquals(listOf("0", "1"), options.symbols)
        assertEquals(listOf(9, 1), options.weights)
        assertEquals(5, options.length)
    }

    @Test
    fun textModeDerivesTheAlphabetAndLength() {
        val options = DemoOptions.parse(arrayOf("--text", "ABRACADABRA"))

        assertEquals(listOf("A", "B", "C", "D", "R"), options.symbols)
        assertEquals(listOf(1, 1, 1, 1, 1), options.weights)
        assertEquals(11, options.length)
        assertEquals("ABRACADABRA", options.text)
    }

    @Test
    fun helpShortCircuitsParsing() {
        val options = DemoOptions.parse(arrayOf("--help"))

        assertTrue(options.help)
        assertTrue(DemoOptions.usageText().contains("--weights"))
    }

    @Test
    fun comparisonCanBeDisabled() {
        assertFalse(DemoOptions.parse(emptyArray()).noHuffman)
        assertTrue(DemoOptions.parse(arrayOf("--no-huffman")).noHuffman)
        assertTrue(DemoOptions.usageText().contains("--no-huffman"))
    }

    @Test
    fun invalidArgumentsAreRejected() {
        assertFailsWith<IllegalArgumentException> { DemoOptions.parse(arrayOf("--nope")) }
        assertFailsWith<IllegalArgumentException> { DemoOptions.parse(arrayOf("--length")) }
        assertFailsWith<IllegalArgumentException> { DemoOptions.parse(arrayOf("--length", "abc")) }
        assertFailsWith<IllegalArgumentException> { DemoOptions.parse(arrayOf("--seed", "1.5")) }
        assertFailsWith<IllegalArgumentException> {
            DemoOptions.parse(arrayOf("--weights", "1,1", "--probabilities", "0.5,0.5"))
        }
        assertFailsWith<IllegalArgumentException> {
            DemoOptions.parse(arrayOf("--text", "ABC", "--length", "3"))
        }
        assertFailsWith<IllegalArgumentException> { DemoOptions.parse(arrayOf("--symbols", "")) }
        assertFailsWith<IllegalArgumentException> { DemoOptions.parse(arrayOf("--weights", "1,x")) }
    }
}
