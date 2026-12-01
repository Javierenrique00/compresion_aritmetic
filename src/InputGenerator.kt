import kotlin.random.Random

/**
 * Generates deterministic sample streams from a [SymbolModel], so demos and tests are reproducible.
 */
object InputGenerator {
    const val MAX_LENGTH = 10_000_000

    /**
     * Draws [length] symbols from [model] using [seed]. The sampling is roulette-wheel selection over
     * the model intervals, so the generated stream follows the configured probabilities.
     */
    fun generate(model: SymbolModel, length: Int, seed: Long): List<String> {
        require(length >= 0) { "length must not be negative, but was $length" }
        require(length <= MAX_LENGTH) { "length must not exceed $MAX_LENGTH, but was $length" }
        if (length == 0) return emptyList()

        val random = Random(seed)
        return List(length) {
            val value = (random.nextDouble() * model.total).toInt().coerceAtMost(model.total - 1)
            model.symbolAt(model.findIndexFor(value))
        }
    }
}
