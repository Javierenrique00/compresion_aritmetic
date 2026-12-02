/**
 * Side-by-side comparison of the arithmetic and Huffman coders fed with the same input stream.
 *
 * Both reports describe the same symbol sequence compressed against the same [SymbolModel], so the
 * deltas below isolate the coding scheme: a prefix code can only spend a whole number of bits per
 * symbol, while the arithmetic coder approaches the entropy bound.
 */
class CodecComparison(
    val arithmetic: CompressionReport,
    val huffman: HuffmanReport,
) {
    /** Codec that produced the smaller payload for a single input stream. */
    enum class Winner { ARITHMETIC, HUFFMAN, TIE }

    init {
        require(arithmetic.inputSymbols == huffman.inputSymbols) {
            "Both reports must describe the same input size, but got " +
                    "${arithmetic.inputSymbols} and ${huffman.inputSymbols}"
        }
    }

    /** Arithmetic payload minus Huffman payload: negative when arithmetic is smaller. */
    val payloadBitDelta: Long get() = arithmetic.payloadBitLength - huffman.payloadBitLength

    /** [payloadBitDelta] as a percentage of the Huffman payload. */
    val payloadPercentDelta: Double
        get() = if (huffman.payloadBitLength == 0L) {
            0.0
        } else {
            100.0 * payloadBitDelta.toDouble() / huffman.payloadBitLength
        }

    /** Which codec produced the smaller payload for this particular input. */
    val winner: Winner
        get() = when {
            payloadBitDelta < 0L -> Winner.ARITHMETIC
            payloadBitDelta > 0L -> Winner.HUFFMAN
            else -> Winner.TIE
        }
}
