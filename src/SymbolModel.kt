import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max

/**
 * Static probability model used by the arithmetic coder.
 *
 * Probabilities are stored as integer frequencies that add up to [total]. Working with integer
 * frequencies keeps the encoder and the decoder arithmetically exact, which is what makes the round
 * trip lossless: both sides always use the same interval boundaries.
 */
class SymbolModel private constructor(
    val symbols: List<String>,
    private val frequencies: IntArray,
    val total: Int,
) {
    init {
        require(symbols.isNotEmpty()) { "The alphabet must contain at least one symbol" }
        require(frequencies.size == symbols.size) {
            "Expected ${symbols.size} frequencies but got ${frequencies.size}"
        }
        val sum = frequencies.sumOf { it.toLong() }
        frequencies.forEach { frequency ->
            require(frequency > 0) { "Every frequency must be positive, but got $frequency" }
        }
        require(sum == total.toLong()) { "Frequencies must add up to $total, but add up to $sum" }
    }

    private val cumulative: IntArray = IntArray(symbols.size + 1).also { bounds ->
        for (index in frequencies.indices) {
            bounds[index + 1] = bounds[index] + frequencies[index]
        }
    }

    private val indexBySymbol: Map<String, Int> = buildMap {
        symbols.forEachIndexed { index, symbol -> put(symbol, index) }
    }

    val size: Int get() = symbols.size

    fun symbolAt(index: Int): String = symbols[index]

    fun frequency(index: Int): Int = frequencies[index]

    /** Inclusive lower bound of the symbol's interval, in frequency units. */
    fun low(index: Int): Int = cumulative[index]

    /** Exclusive upper bound of the symbol's interval, in frequency units. */
    fun high(index: Int): Int = cumulative[index + 1]

    fun probability(index: Int): Double = frequencies[index].toDouble() / total

    fun indexOf(symbol: String): Int = indexBySymbol[symbol]
        ?: throw IllegalArgumentException(
            "Symbol '$symbol' is not part of the model (known symbols: ${symbols.joinToString()})",
        )

    /** Finds the symbol whose cumulative interval contains [value], where `0 <= value < total`. */
    fun findIndexFor(value: Int): Int {
        require(value in 0 until total) { "Cumulative value $value is outside of 0..${total - 1}" }
        var lowIndex = 0
        var highIndex = symbols.lastIndex
        while (lowIndex < highIndex) {
            val middle = (lowIndex + highIndex + 1) ushr 1
            if (cumulative[middle] <= value) lowIndex = middle else highIndex = middle - 1
        }
        return lowIndex
    }

    /** Entropy of the model in bits per symbol: the theoretical lower bound of any code. */
    fun entropyBitsPerSymbol(): Double {
        var entropy = 0.0
        for (frequency in frequencies) {
            val probability = frequency.toDouble() / total
            entropy -= probability * log2(probability)
        }
        return entropy
    }

    override fun toString(): String =
        "SymbolModel(symbols=$symbols, total=$total, frequencies=${frequencies.toList()})"

    companion object {
        /**
         * Total frequency of a model. 2^16 keeps `range * frequency` well inside a [Long] for the
         * 32-bit coder in [ArithmeticEncoder] (2^32 * 2^16 = 2^48).
         */
        const val DEFAULT_TOTAL = 1 shl 16
        const val MAX_TOTAL = 1 shl 16

        /** Every symbol is equally likely, e.g. three symbols -> 1/3 each. */
        fun uniform(symbols: List<String>, total: Int = DEFAULT_TOTAL): SymbolModel =
            fromWeights(symbols, List(symbols.size) { 1 }, total)

        /**
         * Builds a model from relative integer weights, e.g. `[1, 1, 1]` for three symbols with 1/3
         * each, or `[9, 1]` for 90%/10%.
         */
        fun fromWeights(
            symbols: List<String>,
            weights: List<Int>,
            total: Int = DEFAULT_TOTAL,
        ): SymbolModel = fromDoubleWeights(symbols, weights.map { it.toDouble() }, total)

        /**
         * Builds a model from relative probabilities, e.g. `[0.5, 0.3, 0.2]`. The values are
         * normalised, so both fractions and percentages (50, 30, 20) are accepted.
         */
        fun fromProbabilities(
            symbols: List<String>,
            probabilities: List<Double>,
            total: Int = DEFAULT_TOTAL,
        ): SymbolModel = fromDoubleWeights(symbols, probabilities, total)

        /** Rebuilds a model from an already scaled frequency table (used when decoding a header). */
        fun fromFrequencies(symbols: List<String>, frequencies: List<Int>): SymbolModel {
            validateAlphabet(symbols)
            require(frequencies.size == symbols.size) {
                "Expected ${symbols.size} frequencies but got ${frequencies.size}"
            }
            frequencies.forEachIndexed { index, frequency ->
                require(frequency > 0) { "Frequency ${index + 1} must be positive, but was $frequency" }
            }
            val total = frequencies.sumOf { it.toLong() }
            require(total <= MAX_TOTAL) {
                "Total frequency $total exceeds the supported maximum of $MAX_TOTAL"
            }
            return SymbolModel(symbols.toList(), frequencies.toIntArray(), total.toInt())
        }

        private fun fromDoubleWeights(
            symbols: List<String>,
            weights: List<Double>,
            total: Int,
        ): SymbolModel {
            validateAlphabet(symbols)
            require(weights.size == symbols.size) {
                "Expected ${symbols.size} weights but got ${weights.size}"
            }
            weights.forEachIndexed { index, weight ->
                require(weight.isFinite() && weight > 0.0) {
                    "Weight ${index + 1} must be a positive finite number, but was $weight"
                }
            }
            validateTotal(total, symbols.size)

            val weightSum = weights.sum()
            val exact = DoubleArray(symbols.size) { weights[it] / weightSum * total }
            val scaled = IntArray(symbols.size) { max(1, floor(exact[it]).toInt()) }
            val remainders = DoubleArray(symbols.size) { exact[it] - floor(exact[it]) }

            // Hamilton (largest remainder) rounding: every symbol keeps at least one unit and the
            // scaled frequencies add up to `total` exactly.
            var assigned = scaled.sum()
            if (assigned < total) {
                val order = symbols.indices.sortedWith(
                    compareByDescending<Int> { remainders[it] }.thenBy { it },
                )
                var cursor = 0
                while (assigned < total) {
                    scaled[order[cursor % order.size]]++
                    assigned++
                    cursor++
                }
            } else if (assigned > total) {
                var excess = assigned - total
                while (excess > 0) {
                    val candidate = symbols.indices
                        .filter { scaled[it] > 1 }
                        .minWithOrNull(compareBy<Int> { remainders[it] }.thenBy { it })
                        ?: throw IllegalArgumentException(
                            "Cannot scale weights $weights down to a total frequency of $total",
                        )
                    scaled[candidate]--
                    excess--
                }
            }

            return SymbolModel(symbols.toList(), scaled, total)
        }

        private fun validateAlphabet(symbols: List<String>) {
            require(symbols.isNotEmpty()) { "The alphabet must contain at least one symbol" }
            symbols.forEachIndexed { index, symbol ->
                require(symbol.isNotBlank()) { "Symbol ${index + 1} must not be blank" }
            }
            require(symbols.distinct().size == symbols.size) {
                "Duplicate symbols are not allowed: $symbols"
            }
        }

        private fun validateTotal(total: Int, symbolCount: Int) {
            require(total >= symbolCount) {
                "Total frequency $total must be at least the number of symbols ($symbolCount)"
            }
            require(total <= MAX_TOTAL) {
                "Total frequency $total exceeds the supported maximum of $MAX_TOTAL"
            }
        }
    }
}
