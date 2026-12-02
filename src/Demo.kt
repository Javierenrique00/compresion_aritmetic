import java.util.Locale
import kotlin.math.abs

/**
 * Options of the command line demo. The defaults reproduce the reference example: three symbols
 * with weight 1 each, i.e. a probability of 1/3 per symbol.
 */
data class DemoOptions(
    val symbols: List<String>,
    val weights: List<Int>?,
    val probabilities: List<Double>?,
    val length: Int,
    val seed: Long,
    val text: String?,
    val total: Int,
    val noHuffman: Boolean = false,
    val help: Boolean = false,
) {
    companion object {
        const val DEFAULT_SYMBOLS = "A,B,C"
        const val DEFAULT_LENGTH = 500
        const val DEFAULT_SEED = 42L

        private val OPTION_NAMES = listOf(
            "--symbols", "--weights", "--probabilities", "--length", "--seed", "--text",
            "--total", "--no-huffman", "--help",
        )

        fun parse(args: Array<String>): DemoOptions {
            var symbolsArgument: String? = null
            var weightsArgument: String? = null
            var probabilitiesArgument: String? = null
            var lengthArgument: String? = null
            var seedArgument: String? = null
            var textArgument: String? = null
            var totalArgument: String? = null
            var noHuffmanArgument = false

            var index = 0
            while (index < args.size) {
                val raw = args[index]
                val name = raw.substringBefore('=')
                val inlineValue = if (raw.contains('=')) raw.substringAfter('=') else null

                fun value(): String {
                    if (inlineValue != null) return inlineValue
                    index++
                    require(index < args.size) { "Missing value for option '$name'" }
                    return args[index]
                }

                when (name) {
                    "--help", "-h" -> return DemoOptions(
                        symbols = emptyList(),
                        weights = null,
                        probabilities = null,
                        length = 0,
                        seed = 0L,
                        text = null,
                        total = SymbolModel.DEFAULT_TOTAL,
                        help = true,
                    )

                    "--symbols" -> symbolsArgument = value()
                    "--weights" -> weightsArgument = value()
                    "--probabilities" -> probabilitiesArgument = value()
                    "--length" -> lengthArgument = value()
                    "--seed" -> seedArgument = value()
                    "--text" -> textArgument = value()
                    "--total" -> totalArgument = value()
                    "--no-huffman" -> noHuffmanArgument = true
                    else -> throw IllegalArgumentException(
                        "Unknown option '$raw' (expected one of ${OPTION_NAMES.joinToString()})",
                    )
                }
                index++
            }

            require(weightsArgument == null || probabilitiesArgument == null) {
                "--weights and --probabilities cannot be used together"
            }

            val text = textArgument
            val length = when {
                text != null -> {
                    require(lengthArgument == null) {
                        "--length cannot be combined with --text, the text length is used"
                    }
                    text.length
                }

                lengthArgument != null -> parseOptionInt("--length", lengthArgument)
                else -> DEFAULT_LENGTH
            }
            val seed = seedArgument?.let {
                it.toLongOrNull()
                    ?: throw IllegalArgumentException("--seed expects an integer, but got '$it'")
            } ?: DEFAULT_SEED
            val total = totalArgument?.let { parseOptionInt("--total", it) }
                ?: SymbolModel.DEFAULT_TOTAL

            val weights = weightsArgument?.let { parseWeights(it) }
            val probabilities = probabilitiesArgument?.let { parseProbabilities(it) }
            val symbols = symbolsArgument?.let { parseSymbols(it) }
                ?: text?.map { it.toString() }?.distinct()?.sorted()
                ?: DEFAULT_SYMBOLS.split(',')

            require(symbols.isNotEmpty()) { "The alphabet must contain at least one symbol" }

            return DemoOptions(
                symbols = symbols,
                weights = if (probabilities != null) null else weights ?: List(symbols.size) { 1 },
                probabilities = probabilities,
                length = length,
                seed = seed,
                text = text,
                total = total,
                noHuffman = noHuffmanArgument,
            )
        }

        fun usageText(): String = """
            |Arithmetic coding prototype
            |
            |Usage: kotlin run -- [options]
            |
            |Options:
            |  --symbols A,B,C            Alphabet, comma separated. Default: A,B,C
            |  --weights 1,1,1            Relative integer weights (1,1,1 -> 1/3 each). Default: 1,1,1
            |  --probabilities .5,.3,.2   Relative probabilities, normalised internally.
            |                             Alternative to --weights
            |  --length N                 Number of symbols to generate. Default: $DEFAULT_LENGTH
            |  --seed S                   Seed of the generated stream. Default: $DEFAULT_SEED
            |  --text TEXT                Compress this text instead of a generated stream. The alphabet
            |                             defaults to the distinct characters of the text
            |  --total T                  Total frequency of the static model.
            |                             Default: ${SymbolModel.DEFAULT_TOTAL} (max ${SymbolModel.MAX_TOTAL})
            |  --no-huffman               Skip the Huffman comparison (arithmetic coder only)
            |  --help                     Show this help
        """.trimMargin()

        private fun parseSymbols(value: String): List<String> {
            val symbols = value.split(',').map { it.trim() }
            require(symbols.isNotEmpty() && symbols.all { it.isNotEmpty() }) {
                "--symbols expects a comma separated list such as A,B,C"
            }
            return symbols
        }

        private fun parseWeights(value: String): List<Int> {
            val weights = value.split(',').map { it.trim() }
            require(weights.isNotEmpty() && weights.all { it.isNotEmpty() }) {
                "--weights expects a comma separated list such as 1,1,1"
            }
            return weights.map {
                it.toIntOrNull()
                    ?: throw IllegalArgumentException("--weights expects integers, but got '$it'")
            }
        }

        private fun parseProbabilities(value: String): List<Double> {
            val probabilities = value.split(',').map { it.trim() }
            require(probabilities.isNotEmpty() && probabilities.all { it.isNotEmpty() }) {
                "--probabilities expects a comma separated list such as 0.5,0.3,0.2"
            }
            return probabilities.map {
                it.toDoubleOrNull()
                    ?: throw IllegalArgumentException("--probabilities expects numbers, but got '$it'")
            }
        }

        private fun parseOptionInt(option: String, value: String): Int =
            value.toIntOrNull()
                ?: throw IllegalArgumentException("$option expects an integer, but got '$value'")
    }
}

/** Runs the demo: builds a model, generates input, compresses, decompresses and reports the result. */
object ArithmeticDemo {
    private const val PREVIEW_SYMBOLS = 64
    private const val CODE_PREVIEW_SYMBOLS = 8

    fun run(args: Array<String>): Int {
        val options = try {
            DemoOptions.parse(args)
        } catch (e: IllegalArgumentException) {
            System.err.println("error: ${e.message}")
            System.err.println()
            System.err.println(DemoOptions.usageText())
            return 2
        }
        if (options.help) {
            println(DemoOptions.usageText())
            return 0
        }
        return try {
            demonstrate(options)
        } catch (e: IllegalArgumentException) {
            System.err.println("error: ${e.message}")
            2
        }
    }

    private fun demonstrate(options: DemoOptions): Int {
        val model = buildModel(options)
        val input = buildInput(options, model)

        val message = ArithmeticCodec.compress(input, model)
        val decoded = ArithmeticCodec.decompress(message)

        // Also go through the serialised form, which is what a real decoder would receive.
        val serialized = message.toByteArray()
        val restored = CompressedMessage.fromByteArray(serialized)
        val restoredInput = ArithmeticCodec.decompress(restored)
        val report = CompressionReport.measure(message)

        println("=== Arithmetic coding prototype ===")
        println()
        printModel(options, model)
        println()
        printInput(options, input)
        println()
        printSizes(report)
        println()
        if (options.text != null) {
            println("Decompressed text: \"${ArithmeticCodec.decompressText(restored)}\"")
        }
        println(
            "Serialised message: ${serialized.size} bytes, decoding those bytes again: " +
                    if (restoredInput == input) "OK" else "MISMATCH",
        )

        if (decoded != input || restoredInput != input) {
            System.err.println("Round trip FAILED: the decompressed stream differs from the input")
            return 1
        }
        println("Round trip OK: ${input.size}/${input.size} symbols match the input")

        if (options.noHuffman) return 0
        return compareWithHuffman(model, input, report)
    }

    /** Runs the Huffman coder on the exact same input and prints the side-by-side comparison. */
    private fun compareWithHuffman(
        model: SymbolModel,
        input: List<String>,
        arithmeticReport: CompressionReport,
    ): Int {
        val table = HuffmanCodeTable.from(model)
        val message = HuffmanCodec.compress(input, model, table)
        val decoded = HuffmanCodec.decompress(message)

        // Same detour as above: the decoder only ever sees serialised bytes.
        val restored = HuffmanMessage.fromByteArray(message.toByteArray())
        val restoredInput = HuffmanCodec.decompress(restored)
        val report = HuffmanReport.measure(message)

        println()
        printHuffmanModel(model, table)
        println()
        printHuffmanSizes(report)
        println()
        printComparison(CodecComparison(arithmeticReport, report))

        if (decoded != input || restoredInput != input) {
            System.err.println("Huffman round trip FAILED: the decoded stream differs from the input")
            return 1
        }
        println()
        println("Huffman round trip OK: ${input.size}/${input.size} symbols match the input")
        return 0
    }

    private fun buildModel(options: DemoOptions): SymbolModel {
        val probabilities = options.probabilities
        return if (probabilities != null) {
            SymbolModel.fromProbabilities(options.symbols, probabilities, options.total)
        } else {
            SymbolModel.fromWeights(
                options.symbols,
                options.weights ?: List(options.symbols.size) { 1 },
                options.total,
            )
        }
    }

    private fun buildInput(options: DemoOptions, model: SymbolModel): List<String> {
        val text = options.text
            ?: return InputGenerator.generate(model, options.length, options.seed)
        return text.map { it.toString() }
    }

    private fun printModel(options: DemoOptions, model: SymbolModel) {
        println("Model: ${model.size} symbols, total frequency ${model.total}")
        println(
            String.format(
                Locale.ROOT,
                "  %-8s %-8s %-14s %-10s %s",
                "symbol",
                "weight",
                "probability",
                "frequency",
                "interval",
            ),
        )
        val weightSum = options.weights?.sum()
        for (index in 0 until model.size) {
            val weight = options.weights?.get(index)
            val probability = if (weight != null && weightSum != null && weightSum > 0) {
                exactFraction(weight, weightSum)
            } else {
                String.format(Locale.ROOT, "%.4f", model.probability(index))
            }
            println(
                String.format(
                    Locale.ROOT,
                    "  %-8s %-8s %-14s %-10d [%d, %d)",
                    model.symbolAt(index),
                    weight?.toString() ?: "-",
                    probability,
                    model.frequency(index),
                    model.low(index),
                    model.high(index),
                ),
            )
        }
        println(
            String.format(
                Locale.ROOT,
                "Entropy: %.4f bits/symbol",
                model.entropyBitsPerSymbol(),
            ),
        )
    }

    private fun exactFraction(weight: Int, sum: Int): String {
        val divisor = gcd(weight, sum)
        return "${weight / divisor}/${sum / divisor}"
    }

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    private fun printInput(options: DemoOptions, input: List<String>) {
        val description = if (options.text != null) {
            "text from the command line"
        } else {
            "generated with seed ${options.seed}"
        }
        println("Input: ${input.size} symbols ($description)")
        if (input.isEmpty()) {
            println("  <empty>")
            return
        }
        val preview = input.take(PREVIEW_SYMBOLS).joinToString("")
        val suffix = if (input.size > PREVIEW_SYMBOLS) " ..." else ""
        println("  $preview$suffix")
    }

    private fun printSizes(report: CompressionReport) {
        println("Compressed size:")
        println(String.format(Locale.ROOT, "  header           %d bytes", report.headerBytes))
        println(
            String.format(
                Locale.ROOT,
                "  payload          %d bytes (%d bits, %.4f bits/symbol)",
                report.payloadBytes,
                report.payloadBitLength,
                report.bitsPerSymbol,
            ),
        )
        println(String.format(Locale.ROOT, "  total            %d bytes", report.totalBytes))
        println(
            String.format(
                Locale.ROOT,
                "  entropy bound    %.1f bits (%.4f bits/symbol)",
                report.idealPayloadBits,
                report.entropyBitsPerSymbol,
            ),
        )
        println(String.format(Locale.ROOT, "  coding overhead  %.1f bits", report.overheadBits))
        println(
            String.format(
                Locale.ROOT,
                "  naive baseline   %d bytes (1 byte per symbol)",
                report.rawBytes,
            ),
        )
        println(
            String.format(
                Locale.ROOT,
                "  ratio            %.2fx (naive baseline / compressed total)",
                report.compressionRatio,
            ),
        )
    }

    private fun printHuffmanModel(model: SymbolModel, table: HuffmanCodeTable) {
        val preview = (0 until minOf(table.size, CODE_PREVIEW_SYMBOLS))
            .joinToString(", ") { "${table.symbolAt(it)}=${table.length(it)}" }
        val suffix = if (table.size > CODE_PREVIEW_SYMBOLS) ", ..." else ""
        val expected = table.expectedBitsPerSymbol(model)
        println("Huffman coding (same input, same static model):")
        println("  code lengths     $preview$suffix")
        println(
            String.format(
                Locale.ROOT,
                "  average length   %.4f bits/symbol (entropy %.4f, redundancy %.4f)",
                expected,
                model.entropyBitsPerSymbol(),
                expected - model.entropyBitsPerSymbol(),
            ),
        )
    }

    private fun printHuffmanSizes(report: HuffmanReport) {
        println("Compressed size (Huffman):")
        println(String.format(Locale.ROOT, "  header           %d bytes", report.headerBytes))
        println(
            String.format(
                Locale.ROOT,
                "  payload          %d bytes (%d bits, %.4f bits/symbol)",
                report.payloadBytes,
                report.payloadBitLength,
                report.bitsPerSymbol,
            ),
        )
        println(String.format(Locale.ROOT, "  total            %d bytes", report.totalBytes))
        println(
            String.format(
                Locale.ROOT,
                "  entropy bound    %.1f bits (%.4f bits/symbol)",
                report.idealPayloadBits,
                report.entropyBitsPerSymbol,
            ),
        )
        println(String.format(Locale.ROOT, "  coding overhead  %.1f bits", report.overheadBits))
        println(
            String.format(
                Locale.ROOT,
                "  naive baseline   %d bytes (1 byte per symbol)",
                report.rawBytes,
            ),
        )
        println(
            String.format(
                Locale.ROOT,
                "  ratio            %.2fx (naive baseline / compressed total)",
                report.compressionRatio,
            ),
        )
    }

    private fun printComparison(comparison: CodecComparison) {
        val arithmetic = comparison.arithmetic
        val huffman = comparison.huffman
        println("Comparison: arithmetic vs Huffman (same input)")
        comparisonRow("metric", "arithmetic", "huffman")
        comparisonRow(
            "payload bits",
            arithmetic.payloadBitLength.toString(),
            huffman.payloadBitLength.toString(),
        )
        comparisonRow(
            "payload bytes",
            arithmetic.payloadBytes.toString(),
            huffman.payloadBytes.toString(),
        )
        comparisonRow(
            "bits/symbol",
            String.format(Locale.ROOT, "%.4f", arithmetic.bitsPerSymbol),
            String.format(Locale.ROOT, "%.4f", huffman.bitsPerSymbol),
        )
        comparisonRow(
            "header bytes",
            arithmetic.headerBytes.toString(),
            huffman.headerBytes.toString(),
        )
        comparisonRow(
            "total bytes",
            arithmetic.totalBytes.toString(),
            huffman.totalBytes.toString(),
        )
        comparisonRow(
            "compression ratio",
            String.format(Locale.ROOT, "%.2fx", arithmetic.compressionRatio),
            String.format(Locale.ROOT, "%.2fx", huffman.compressionRatio),
        )
        comparisonRow(
            "overhead vs entropy",
            String.format(Locale.ROOT, "%.1f bits", arithmetic.overheadBits),
            String.format(Locale.ROOT, "%.1f bits", huffman.overheadBits),
        )
        println("  ${describeWinner(comparison)}")
    }

    private fun comparisonRow(metric: String, arithmetic: String, huffman: String) {
        println(String.format(Locale.ROOT, "  %-20s %-14s %s", metric, arithmetic, huffman))
    }

    private fun describeWinner(comparison: CodecComparison): String {
        val bits = abs(comparison.payloadBitDelta)
        val percent = abs(comparison.payloadPercentDelta)
        return when (comparison.winner) {
            CodecComparison.Winner.TIE -> "=> both codecs produce the same payload size"
            CodecComparison.Winner.ARITHMETIC -> String.format(
                Locale.ROOT,
                "=> arithmetic payload is %d bits (%.1f%%) smaller",
                bits,
                percent,
            )

            CodecComparison.Winner.HUFFMAN -> String.format(
                Locale.ROOT,
                "=> Huffman payload is %d bits (%.1f%%) smaller",
                bits,
                percent,
            )
        }
    }
}

