import kotlin.math.log2
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HuffmanCodecTest {
    private val defaultModel = SymbolModel.fromWeights(listOf("A", "B", "C"), listOf(1, 1, 1))

    @Test
    fun codeLengthsOfThreeEquallyLikelySymbols() {
        val table = HuffmanCodeTable.from(defaultModel)

        // One symbol has to pay the short code: 1 + 0.5 + 0.5 == 1 (Kraft).
        assertEquals(listOf(1, 2, 2), (0 until table.size).map { table.length(it) })
    }

    @Test
    fun codeLengthsOfASkewedBinaryModel() {
        val model = SymbolModel.fromWeights(listOf("0", "1"), listOf(9, 1))
        val table = HuffmanCodeTable.from(model)

        // Two symbols can never be coded in less than one bit each, whatever the skew.
        assertEquals(listOf(1, 1), (0 until table.size).map { table.length(it) })
    }

    @Test
    fun codeBitsMatchTheCodeStrings() {
        val table = HuffmanCodeTable.from(defaultModel)

        (0 until table.size).forEach { index ->
            val bits = table.codeBits(index)
            assertEquals(table.length(index), bits.size)
            assertTrue(bits.all { it == 0 || it == 1 }, "code $index is not binary: ${bits.toList()}")
            assertEquals(table.codeString(index), bits.joinToString("") { it.toString() })
        }
    }

    @Test
    fun codesArePrefixFree() {
        val models = listOf(
            defaultModel,
            SymbolModel.fromWeights(listOf("0", "1"), listOf(9, 1)),
            SymbolModel.fromProbabilities(listOf("a", "b", "c", "d"), listOf(0.4, 0.2, 0.2, 0.2)),
            SymbolModel.fromWeights(listOf("w", "x", "y", "z"), listOf(1000, 1, 1, 1)),
            SymbolModel.uniform(listOf("aa", "bb", "cc", "dd", "ee")),
        )

        models.forEach { model ->
            val table = HuffmanCodeTable.from(model)
            val codes = (0 until table.size).map { table.codeString(it) }
            assertEquals(codes.distinct().size, codes.size, "duplicate codes in $codes")
            for (first in codes.indices) {
                for (second in codes.indices) {
                    if (first == second) continue
                    assertTrue(
                        !codes[second].startsWith(codes[first]),
                        "code '${codes[first]}' is a prefix of '${codes[second]}'",
                    )
                }
            }
        }
    }

    @Test
    fun kraftSumIsExactlyOne() {
        val models = listOf(
            SymbolModel.uniform(listOf("X")),
            defaultModel,
            SymbolModel.fromWeights(listOf("0", "1"), listOf(9, 1)),
            SymbolModel.fromProbabilities(listOf("a", "b", "c", "d"), listOf(0.4, 0.2, 0.2, 0.2)),
            SymbolModel.uniform(listOf("a", "b", "c", "d", "e")),
        )

        models.forEach { model ->
            assertEquals(
                1.0,
                HuffmanCodeTable.from(model).kraftSum(),
                1e-9,
                "Kraft sum for $model",
            )
        }
    }

    @Test
    fun averageLengthIsWithinOneBitOfTheEntropy() {
        val models = listOf(
            defaultModel,
            SymbolModel.fromWeights(listOf("0", "1"), listOf(9, 1)),
            SymbolModel.fromProbabilities(listOf("a", "b", "c", "d"), listOf(0.4, 0.2, 0.2, 0.2)),
            SymbolModel.fromWeights(listOf("A", "B", "C"), listOf(1000, 1, 1)),
            SymbolModel.uniform(listOf("a", "b", "c", "d", "e")),
        )

        models.forEach { model ->
            val table = HuffmanCodeTable.from(model)
            val entropy = model.entropyBitsPerSymbol()
            val average = table.expectedBitsPerSymbol(model)
            assertTrue(average >= entropy - 1e-9, "average $average undercuts entropy $entropy")
            assertTrue(average < entropy + 1.0, "average $average exceeds entropy + 1 ($entropy)")
        }
    }

    @Test
    fun roundTripOfThreeEquallyLikelySymbols() {
        val input = InputGenerator.generate(defaultModel, length = 1000, seed = 7)

        val message = HuffmanCodec.compress(input, defaultModel)

        assertEquals(1000, input.size)
        assertEquals(input, HuffmanCodec.decompress(message))
    }

    @Test
    fun skewedModelRoundTrips() {
        val model = SymbolModel.fromWeights(listOf("0", "1"), listOf(9, 1))
        val input = InputGenerator.generate(model, length = 5000, seed = 3)

        val message = HuffmanCodec.compress(input, model)

        assertEquals(input, HuffmanCodec.decompress(message))
        assertEquals(5000L, message.payloadBitLength)
    }

    @Test
    fun singleSymbolAlphabetNeedsNoBits() {
        val model = SymbolModel.uniform(listOf("X"))
        val input = List(100) { "X" }

        val message = HuffmanCodec.compress(input, model)

        assertEquals(input, HuffmanCodec.decompress(message))
        assertEquals(0, HuffmanCodeTable.from(model).length(0))
        assertEquals(0L, message.payloadBitLength)
        assertEquals(0, message.payload.size)
    }

    @Test
    fun emptyInputRoundTrips() {
        val model = SymbolModel.fromWeights(listOf("A", "B"), listOf(1, 1))

        val message = HuffmanCodec.compress(emptyList(), model)

        assertEquals(0, message.symbolCount)
        assertEquals(0L, message.payloadBitLength)
        assertEquals(emptyList(), HuffmanCodec.decompress(message))
    }

    @Test
    fun textRoundTrip() {
        val model = SymbolModel.fromWeights(listOf("A", "B"), listOf(3, 1))
        val text = "ABABABBA"

        val message = HuffmanCodec.compressText(text, model)

        assertEquals(text, HuffmanCodec.decompressText(message))
    }

    @Test
    fun containerSupportsMultiCharacterAndUnicodeSymbols() {
        val symbols = listOf("aa", "\u00e9", "\u65e5\u672c")
        val model = SymbolModel.uniform(symbols)
        val input = listOf("aa", "\u00e9", "\u65e5\u672c", "\u00e9")

        val compressed = HuffmanCodec.compress(input, model)
        val restored = HuffmanMessage.fromByteArray(compressed.toByteArray())

        assertEquals(symbols, restored.model.symbols)
        assertEquals(input, HuffmanCodec.decompress(restored))
    }

    @Test
    fun messageRoundTripsThroughBytes() {
        val model = SymbolModel.fromWeights(listOf("A", "B", "C"), listOf(3, 2, 1))
        val input = InputGenerator.generate(model, length = 200, seed = 11)
        val message = HuffmanCodec.compress(input, model)

        val restored = HuffmanMessage.fromByteArray(message.toByteArray())

        assertEquals(message.symbolCount, restored.symbolCount)
        assertEquals(model.symbols, restored.model.symbols)
        assertEquals(model.total, restored.model.total)
        for (index in 0 until model.size) {
            assertEquals(model.frequency(index), restored.model.frequency(index))
        }
        assertContentEquals(message.payload, restored.payload)
        assertEquals(input, HuffmanCodec.decompress(restored))
    }

    @Test
    fun malformedContainersAreRejected() {
        val model = SymbolModel.uniform(listOf("A", "B"))
        val valid = HuffmanCodec.compress(listOf("A", "B", "A"), model).toByteArray()

        assertFailsWith<IllegalArgumentException> { HuffmanMessage.fromByteArray(ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { HuffmanMessage.fromByteArray(ByteArray(12)) }
        assertFailsWith<IllegalArgumentException> { HuffmanMessage.fromByteArray(valid.copyOf(10)) }

        val badMagic = valid.copyOf()
        badMagic[0] = 0
        assertFailsWith<IllegalArgumentException> { HuffmanMessage.fromByteArray(badMagic) }

        val badVersion = valid.copyOf()
        badVersion[4] = 99
        assertFailsWith<IllegalArgumentException> { HuffmanMessage.fromByteArray(badVersion) }

        val badCount = valid.copyOf()
        badCount.fill(0xFF.toByte(), 5, 9)
        assertFailsWith<IllegalArgumentException> { HuffmanMessage.fromByteArray(badCount) }

        // Header: 13 bytes, then a 2-byte symbol length, the symbol byte and its 4-byte frequency.
        val badFrequency = valid.copyOf()
        badFrequency.fill(0, 16, 20)
        assertFailsWith<IllegalArgumentException> { HuffmanMessage.fromByteArray(badFrequency) }
    }

    @Test
    fun arithmeticMessagesAreNotHuffmanMessages() {
        val model = SymbolModel.uniform(listOf("A", "B"))
        val arithmetic = ArithmeticCodec.compress(listOf("A", "B"), model).toByteArray()

        val error = assertFailsWith<IllegalArgumentException> {
            HuffmanMessage.fromByteArray(arithmetic)
        }
        assertTrue(error.message!!.contains("magic"))
    }

    @Test
    fun bothCodecsDecodeTheSameStream() {
        val input = InputGenerator.generate(defaultModel, length = 1000, seed = 7)

        val arithmetic = ArithmeticCodec.compress(input, defaultModel)
        val huffman = HuffmanCodec.compress(input, defaultModel)

        assertEquals(input, ArithmeticCodec.decompress(arithmetic))
        assertEquals(input, HuffmanCodec.decompress(huffman))
        assertEquals(arithmetic.symbolCount, huffman.symbolCount)

        val arithmeticHeader = arithmetic.toByteArray().size - arithmetic.payload.size
        val huffmanHeader = huffman.toByteArray().size - huffman.payload.size
        assertEquals(arithmeticHeader, huffmanHeader, "both headers must cost the same bytes")
    }

    @Test
    fun huffmanPaysItsIntegerLengthPenaltyOnTheDefaultModel() {
        val input = InputGenerator.generate(defaultModel, length = 500, seed = 42)

        val arithmetic = CompressionReport.measure(ArithmeticCodec.compress(input, defaultModel))
        val huffman = HuffmanReport.measure(HuffmanCodec.compress(input, defaultModel))
        val comparison = CodecComparison(arithmetic, huffman)

        assertEquals(500, huffman.inputSymbols)
        assertEquals(5.0 / 3.0, huffman.expectedBitsPerSymbol, 1e-3)
        assertEquals(0.0817, huffman.redundancyBitsPerSymbol, 1e-3)
        assertTrue(
            comparison.payloadBitDelta < 0,
            "arithmetic should be smaller, delta was ${comparison.payloadBitDelta}",
        )
        assertEquals(CodecComparison.Winner.ARITHMETIC, comparison.winner)
        assertTrue(
            arithmetic.overheadBits < 16.0,
            "the arithmetic coder must stay within a few finishing bits",
        )
    }

    @Test
    fun huffmanCannotBeatOneBitPerSymbolOnABinaryModel() {
        val model = SymbolModel.fromWeights(listOf("0", "1"), listOf(9, 1))
        val input = InputGenerator.generate(model, length = 5000, seed = 3)

        val arithmetic = ArithmeticCodec.compress(input, model)
        val huffman = HuffmanCodec.compress(input, model)

        assertEquals(input.size.toLong(), huffman.payloadBitLength)
        assertTrue(
            arithmetic.payloadBitLength * 2 < huffman.payloadBitLength,
            "arithmetic spent ${arithmetic.payloadBitLength} bits, Huffman ${huffman.payloadBitLength}",
        )
        assertEquals(
            0.531,
            HuffmanCodeTable.from(model).expectedBitsPerSymbol(model) - model.entropyBitsPerSymbol(),
            1e-3,
        )
    }

    @Test
    fun huffmanCanWinOnAStreamOfTheMostLikelySymbol() {
        val model = SymbolModel.fromProbabilities(listOf("a", "b", "c", "d"), listOf(0.4, 0.2, 0.2, 0.2))
        val table = HuffmanCodeTable.from(model)

        // 1 bit is less than the 1.32 bits of self-information of a 40% symbol, so a stream made
        // only of that symbol is cheaper as a prefix code. This is the exception the average hides.
        assertEquals(listOf(1, 3, 3, 2), (0 until table.size).map { table.length(it) })

        val input = List(100) { "a" }
        val arithmetic = ArithmeticCodec.compress(input, model)
        val huffman = HuffmanCodec.compress(input, model)

        assertEquals(100L, huffman.payloadBitLength)
        assertTrue(
            arithmetic.payloadBitLength > huffman.payloadBitLength,
            "arithmetic spent ${arithmetic.payloadBitLength} bits on 100 'a's, Huffman 100",
        )
        assertEquals(input, HuffmanCodec.decompress(huffman))
    }

    @Test
    fun deepTreesWithLongCodesStillRoundTrip() {
        // Fibonacci weights maximise the Huffman depth: 22 of them add up to 46367, just under the
        // 65536 total limit, and the deepest code ends up 21 bits long.
        val fibonacci = mutableListOf(1, 1)
        while (fibonacci.size < 22) {
            fibonacci += fibonacci[fibonacci.size - 1] + fibonacci[fibonacci.size - 2]
        }
        val symbols = fibonacci.indices.map { "s$it" }
        val model = SymbolModel.fromFrequencies(symbols, fibonacci)

        val table = HuffmanCodeTable.from(model)
        assertEquals(21, (0 until table.size).maxOf { table.length(it) })
        assertEquals(1.0, table.kraftSum(), 1e-9)

        // Worst case ordering: the longest codes come first, so the payload starts deep in the tree.
        val input = symbols.reversed()
        val message = HuffmanCodec.compress(input, model)

        assertEquals(
            input.sumOf { symbol -> table.length(model.indexOf(symbol)).toLong() },
            message.payloadBitLength,
        )
        assertEquals(input, HuffmanCodec.decompress(message))
        assertEquals(
            input,
            HuffmanCodec.decompress(HuffmanMessage.fromByteArray(message.toByteArray())),
        )
    }

    @Test
    fun reportMatchesTheCompressedMessage() {
        val input = InputGenerator.generate(defaultModel, length = 300, seed = 5)
        val message = HuffmanCodec.compress(input, defaultModel)

        val report = HuffmanReport.measure(message)

        assertEquals(300, report.inputSymbols)
        assertEquals(message.payload.size, report.payloadBytes)
        assertEquals(message.payloadBitLength, report.payloadBitLength)
        assertEquals(message.toByteArray().size, report.totalBytes)
        assertTrue(report.headerBytes > 0)
        assertEquals(300 * log2(3.0), report.idealPayloadBits, 1e-6)
        // 5/3 bits per symbol for three (almost) equally likely symbols: 500 bits, minus the tiny
        // rounding of the scaled frequency table.
        assertEquals(500.0, report.expectedPayloadBits, 0.01)
        assertEquals(
            300 * report.expectedBitsPerSymbol,
            report.expectedPayloadBits,
            1e-9,
        )
        assertEquals(
            report.expectedBitsPerSymbol - report.entropyBitsPerSymbol,
            report.redundancyBitsPerSymbol,
            1e-12,
        )
        assertTrue(report.compressionRatio > 1.0)

        val emptyReport = HuffmanReport.measure(HuffmanCodec.compress(emptyList(), defaultModel))
        assertEquals(0, emptyReport.inputSymbols)
        assertEquals(0.0, emptyReport.idealPayloadBits, 0.0)
        assertEquals(0.0, emptyReport.bitsPerSymbol, 0.0)
    }
}
