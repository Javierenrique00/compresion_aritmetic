import kotlin.math.log2
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ArithmeticCodecTest {
    @Test
    fun roundTripOfThreeEquallyLikelySymbols() {
        val model = SymbolModel.fromWeights(listOf("A", "B", "C"), listOf(1, 1, 1))
        val input = InputGenerator.generate(model, length = 1000, seed = 7)

        val message = ArithmeticCodec.compress(input, model)
        val decoded = ArithmeticCodec.decompress(message)

        assertEquals(1000, input.size)
        assertEquals(input, decoded)
    }

    @Test
    fun payloadRespectsTheEntropyBound() {
        val model = SymbolModel.uniform(listOf("A", "B", "C"))
        val input = InputGenerator.generate(model, length = 1000, seed = 7)
        val message = ArithmeticCodec.compress(input, model)

        val idealBits = input.size * log2(3.0)
        assertTrue(
            message.payloadBitLength <= idealBits + 16,
            "payload of ${message.payloadBitLength} bits exceeds the entropy bound of $idealBits bits",
        )
        assertTrue(
            message.payloadBitLength > idealBits - 16,
            "payload of ${message.payloadBitLength} bits is suspiciously below $idealBits bits",
        )
    }

    @Test
    fun skewedModelCompressesBelowOneBitPerSymbol() {
        val model = SymbolModel.fromWeights(listOf("0", "1"), listOf(9, 1))
        val input = InputGenerator.generate(model, length = 5000, seed = 3)

        val message = ArithmeticCodec.compress(input, model)
        val decoded = ArithmeticCodec.decompress(message)

        assertEquals(input, decoded)
        assertTrue(
            message.payloadBitLength < input.size,
            "expected fewer than ${input.size} bits, got ${message.payloadBitLength}",
        )
    }

    @Test
    fun singleSymbolAlphabetNeedsAlmostNoBits() {
        val model = SymbolModel.uniform(listOf("X"))
        val input = List(100) { "X" }

        val message = ArithmeticCodec.compress(input, model)
        val decoded = ArithmeticCodec.decompress(message)

        assertEquals(input, decoded)
        assertTrue(message.payload.size <= 1, "expected at most 1 payload byte, got ${message.payload.size}")
    }

    @Test
    fun emptyInputRoundTrips() {
        val model = SymbolModel.fromWeights(listOf("A", "B"), listOf(1, 1))

        val message = ArithmeticCodec.compress(emptyList(), model)
        val decoded = ArithmeticCodec.decompress(message)

        assertEquals(0, message.symbolCount)
        assertEquals(emptyList(), decoded)
    }

    @Test
    fun textRoundTrip() {
        val model = SymbolModel.fromWeights(listOf("A", "B"), listOf(3, 1))
        val text = "ABABABBA"

        val message = ArithmeticCodec.compressText(text, model)

        assertEquals(text, ArithmeticCodec.decompressText(message))
    }

    @Test
    fun unknownSymbolsInTheInputAreReported() {
        val model = SymbolModel.fromWeights(listOf("A", "B"), listOf(1, 1))

        val error = assertFailsWith<IllegalArgumentException> {
            ArithmeticCodec.compress(listOf("A", "Z"), model)
        }
        assertTrue(error.message!!.contains("Z"))
    }

    @Test
    fun everySeedAndModelRoundTrips() {
        val models = listOf(
            SymbolModel.uniform(listOf("A", "B", "C")),
            SymbolModel.fromWeights(listOf("0", "1"), listOf(9, 1)),
            SymbolModel.fromWeights(listOf("+", "-", "*", "/"), listOf(1000, 1, 1, 1)),
        )
        val seeds = listOf(0L, 1L, 42L, -7L)
        val lengths = listOf(1, 17, 1000)

        models.forEach { model ->
            seeds.forEach { seed ->
                lengths.forEach { length ->
                    val input = InputGenerator.generate(model, length, seed)
                    val decoded = ArithmeticCodec.decompress(ArithmeticCodec.compress(input, model))
                    assertEquals(input, decoded, "model=$model seed=$seed length=$length")
                }
            }
        }
    }

    @Test
    fun encoderRejectsOutOfRangeIndexes() {
        val encoder = ArithmeticEncoder(SymbolModel.uniform(listOf("A", "B")))

        assertFailsWith<IllegalArgumentException> { encoder.encodeIndex(2) }
        assertFailsWith<IllegalArgumentException> { encoder.encodeIndex(-1) }
    }

    @Test
    fun decoderStopsAtTheStoredSymbolCount() {
        val model = SymbolModel.fromWeights(listOf("A", "B"), listOf(1, 1))
        val input = InputGenerator.generate(model, length = 50, seed = 21)
        val message = ArithmeticCodec.compress(input, model)

        val prefix = ArithmeticCodec.decompress(
            CompressedMessage(model, symbolCount = 10, payload = message.payload),
        )

        assertEquals(input.take(10), prefix)
    }

    @Test
    fun containerKeepsModelAndPayload() {
        val model = SymbolModel.fromWeights(listOf("0", "1"), listOf(3, 1))
        val input = InputGenerator.generate(model, length = 200, seed = 11)
        val message = ArithmeticCodec.compress(input, model)

        val restored = CompressedMessage.fromByteArray(message.toByteArray())

        assertEquals(message.symbolCount, restored.symbolCount)
        assertEquals(model.symbols, restored.model.symbols)
        assertEquals(model.total, restored.model.total)
        for (index in 0 until model.size) {
            assertEquals(model.frequency(index), restored.model.frequency(index))
        }
        assertContentEquals(message.payload, restored.payload)
        assertEquals(input, ArithmeticCodec.decompress(restored))
    }

    @Test
    fun containerSupportsMultiCharacterAndUnicodeSymbols() {
        val symbols = listOf("aa", "\u00e9", "\u65e5\u672c")
        val model = SymbolModel.uniform(symbols)
        val input = listOf("aa", "\u00e9", "\u65e5\u672c", "\u00e9")

        val compressed = ArithmeticCodec.compress(input, model)
        val restored = CompressedMessage.fromByteArray(compressed.toByteArray())

        assertEquals(symbols, restored.model.symbols)
        assertEquals(input, ArithmeticCodec.decompress(restored))
    }

    @Test
    fun malformedContainersAreRejected() {
        val model = SymbolModel.uniform(listOf("A", "B"))
        val valid = ArithmeticCodec.compress(listOf("A", "B", "A"), model).toByteArray()

        assertFailsWith<IllegalArgumentException> { CompressedMessage.fromByteArray(ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { CompressedMessage.fromByteArray(ByteArray(12)) }
        assertFailsWith<IllegalArgumentException> { CompressedMessage.fromByteArray(valid.copyOf(10)) }

        val badMagic = valid.copyOf()
        badMagic[0] = 0
        assertFailsWith<IllegalArgumentException> { CompressedMessage.fromByteArray(badMagic) }

        val badVersion = valid.copyOf()
        badVersion[4] = 99
        assertFailsWith<IllegalArgumentException> { CompressedMessage.fromByteArray(badVersion) }

        val badCount = valid.copyOf()
        badCount.fill(0xFF.toByte(), 5, 9)
        assertFailsWith<IllegalArgumentException> { CompressedMessage.fromByteArray(badCount) }

        // Header: 13 bytes, then a 2-byte symbol length, the symbol byte and its 4-byte frequency.
        val badFrequency = valid.copyOf()
        badFrequency.fill(0, 16, 20)
        assertFailsWith<IllegalArgumentException> { CompressedMessage.fromByteArray(badFrequency) }
    }

    @Test
    fun reportMatchesTheCompressedMessage() {
        val model = SymbolModel.uniform(listOf("A", "B", "C"))
        val input = InputGenerator.generate(model, length = 300, seed = 5)
        val message = ArithmeticCodec.compress(input, model)

        val report = CompressionReport.measure(message)

        assertEquals(300, report.inputSymbols)
        assertEquals(message.payload.size, report.payloadBytes)
        assertEquals(message.payloadBitLength, report.payloadBitLength)
        assertEquals(message.toByteArray().size, report.totalBytes)
        assertTrue(report.headerBytes > 0)
        assertEquals(300 * log2(3.0), report.idealPayloadBits, 1e-6)
        assertTrue(report.overheadBits in -1.0..16.0, "overhead was ${report.overheadBits} bits")
        assertTrue(report.compressionRatio > 1.0)

        val emptyReport = CompressionReport.measure(ArithmeticCodec.compress(emptyList(), model))
        assertEquals(0, emptyReport.inputSymbols)
        assertEquals(0.0, emptyReport.idealPayloadBits, 0.0)
        assertEquals(0.0, emptyReport.bitsPerSymbol, 0.0)
    }
}
