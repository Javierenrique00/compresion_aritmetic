import kotlin.math.abs
import kotlin.math.log2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SymbolModelTest {
    @Test
    fun uniformWeightsSplitTheTotalEvenly() {
        val model = SymbolModel.fromWeights(listOf("A", "B", "C"), listOf(1, 1, 1))

        assertEquals(3, model.size)
        assertEquals(SymbolModel.DEFAULT_TOTAL, model.total)
        assertEquals(listOf(21846, 21845, 21845), (0 until model.size).map { model.frequency(it) })
        assertEquals(model.total, (0 until model.size).sumOf { model.frequency(it) })

        val expected = 1.0 / 3.0
        (0 until model.size).forEach { index ->
            assertTrue(
                abs(model.probability(index) - expected) < 1.0 / SymbolModel.DEFAULT_TOTAL,
                "symbol ${model.symbolAt(index)} should be 1/3 but was ${model.probability(index)}",
            )
        }
    }

    @Test
    fun scaledFrequenciesAlwaysAddUpToTheTotal() {
        val models = listOf(
            SymbolModel.fromWeights(listOf("A", "B"), listOf(9, 1)),
            SymbolModel.fromWeights(listOf("A", "B", "C", "D"), listOf(1, 1, 1, 1)),
            SymbolModel.fromWeights(listOf("A", "B", "C"), listOf(1, 1, 1), total = 7),
            SymbolModel.fromWeights(listOf("A", "B", "C"), listOf(1000, 1, 1)),
        )

        models.forEach { model ->
            assertEquals(model.total, (0 until model.size).sumOf { model.frequency(it) })
            (0 until model.size).forEach { index -> assertTrue(model.frequency(index) >= 1) }
        }
    }

    @Test
    fun cumulativeIntervalsCoverTheWholeRange() {
        val model = SymbolModel.fromProbabilities(listOf("a", "b", "c"), listOf(0.5, 0.3, 0.2))

        assertEquals(0, model.low(0))
        assertEquals(model.total, model.high(model.size - 1))
        for (index in 0 until model.size - 1) {
            assertEquals(model.high(index), model.low(index + 1))
        }
    }

    @Test
    fun findIndexForReturnsTheOwningSymbolOfEveryValue() {
        val model = SymbolModel.fromWeights(listOf("x", "y", "z"), listOf(2, 1, 1))

        for (value in 0 until model.total) {
            val index = model.findIndexFor(value)
            assertTrue(value >= model.low(index) && value < model.high(index))
        }
    }

    @Test
    fun singleSymbolModelHasZeroEntropy() {
        val model = SymbolModel.uniform(listOf("X"))

        assertEquals(1, model.size)
        assertEquals(model.total, model.frequency(0))
        assertEquals(0.0, model.entropyBitsPerSymbol(), 1e-12)
        assertEquals("X", model.symbolAt(model.findIndexFor(123)))
    }

    @Test
    fun entropyOfAModelMatchesItsFormula() {
        val uniform = SymbolModel.uniform(listOf("A", "B", "C"))
        assertEquals(log2(3.0), uniform.entropyBitsPerSymbol(), 1e-9)

        val skewed = SymbolModel.fromWeights(listOf("0", "1"), listOf(9, 1))
        val expected = -(0.9 * log2(0.9) + 0.1 * log2(0.1))
        assertEquals(expected, skewed.entropyBitsPerSymbol(), 1e-3)
    }

    @Test
    fun unknownSymbolsAreRejected() {
        val model = SymbolModel.uniform(listOf("A", "B"))

        val error = assertFailsWith<IllegalArgumentException> { model.indexOf("Z") }
        assertTrue(error.message!!.contains("Z"))
    }

    @Test
    fun invalidDefinitionsAreRejected() {
        assertFailsWith<IllegalArgumentException> { SymbolModel.fromWeights(emptyList(), emptyList()) }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromWeights(listOf("A", "B"), listOf(1))
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromWeights(listOf("A", "B"), listOf(1, 0))
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromWeights(listOf("A", "B"), listOf(1, -3))
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromWeights(listOf("A", "A"), listOf(1, 1))
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromWeights(listOf("A", " "), listOf(1, 1))
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromWeights(listOf("A", "B", "C"), listOf(1, 1, 1), total = 2)
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromWeights(listOf("A"), listOf(1), total = SymbolModel.MAX_TOTAL + 1)
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromProbabilities(listOf("A", "B"), listOf(0.5, 0.0))
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromProbabilities(listOf("A", "B"), listOf(Double.NaN, 0.5))
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromFrequencies(listOf("A"), listOf(0))
        }
        assertFailsWith<IllegalArgumentException> {
            SymbolModel.fromFrequencies(listOf("A"), listOf(SymbolModel.MAX_TOTAL + 1))
        }
    }

    @Test
    fun fromFrequenciesKeepsTheExactTable() {
        val model = SymbolModel.fromFrequencies(listOf("A", "B"), listOf(3, 5))

        assertEquals(8, model.total)
        assertEquals(0, model.low(0))
        assertEquals(3, model.high(0))
        assertEquals(3, model.low(1))
        assertEquals(8, model.high(1))
        assertEquals(1, model.indexOf("B"))
        assertEquals(0, model.findIndexFor(2))
        assertEquals(1, model.findIndexFor(3))
    }
}
