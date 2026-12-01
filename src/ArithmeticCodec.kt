import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException

/**
 * A compressed arithmetic-coded message.
 *
 * The message is self-contained: it carries the static model (symbols + scaled frequencies), the
 * number of symbols and the arithmetic-coded payload, so decompression only needs these bytes.
 */
class CompressedMessage(
    val model: SymbolModel,
    val symbolCount: Int,
    val payload: ByteArray,
    val payloadBitLength: Long = payload.size.toLong() * BITS_PER_BYTE,
) {
    init {
        require(symbolCount >= 0) { "symbolCount must not be negative, but was $symbolCount" }
        require(payloadBitLength >= 0) {
            "payloadBitLength must not be negative, but was $payloadBitLength"
        }
        require(payloadBitLength <= payload.size.toLong() * BITS_PER_BYTE) {
            "payloadBitLength ($payloadBitLength) cannot exceed the capacity of ${payload.size} bytes"
        }
    }

    /**
     * Serialises the message:
     * ```
     *  0  magic "ACP1"                                        4 bytes
     *  4  format version = 1                                  1 byte
     *  5  symbolCount                                         4 bytes
     *  9  symbol table size                                   4 bytes
     * 13  per symbol: 2-byte UTF-8 length, UTF-8 bytes, 4-byte frequency
     *     arithmetic-coded payload
     * ```
     */
    fun toByteArray(): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { output ->
            output.write(MAGIC)
            output.writeByte(FORMAT_VERSION)
            output.writeInt(symbolCount)
            output.writeInt(model.size)
            model.symbols.forEachIndexed { index, symbol ->
                val symbolBytes = symbol.toByteArray(Charsets.UTF_8)
                require(symbolBytes.size <= MAX_SYMBOL_BYTES) {
                    "Symbol '$symbol' is too long (max $MAX_SYMBOL_BYTES UTF-8 bytes)"
                }
                output.writeShort(symbolBytes.size)
                output.write(symbolBytes)
                output.writeInt(model.frequency(index))
            }
            output.write(payload)
        }
        return buffer.toByteArray()
    }

    companion object {
        fun fromByteArray(bytes: ByteArray): CompressedMessage {
            require(bytes.size >= MIN_HEADER_BYTES) {
                "A compressed message needs at least $MIN_HEADER_BYTES header bytes, " +
                        "but got ${bytes.size}"
            }
            val input = DataInputStream(ByteArrayInputStream(bytes))
            try {
                val magic = ByteArray(MAGIC.size)
                input.readFully(magic)
                require(magic.contentEquals(MAGIC)) {
                    "Not an arithmetic-coded message: unexpected magic number"
                }
                val version = input.readUnsignedByte()
                require(version == FORMAT_VERSION) { "Unsupported format version $version" }
                val symbolCount = input.readInt()
                require(symbolCount >= 0) { "Invalid symbol count $symbolCount" }
                val tableSize = input.readInt()
                require(tableSize in 1..MAX_SYMBOLS) { "Invalid symbol table size $tableSize" }

                val symbols = ArrayList<String>(tableSize)
                val frequencies = IntArray(tableSize)
                repeat(tableSize) { index ->
                    val symbolLength = input.readUnsignedShort()
                    require(symbolLength in 1..MAX_SYMBOL_BYTES) {
                        "Invalid symbol length $symbolLength for symbol ${index + 1}"
                    }
                    val symbolBytes = ByteArray(symbolLength)
                    input.readFully(symbolBytes)
                    symbols += String(symbolBytes, Charsets.UTF_8)
                    frequencies[index] = input.readInt()
                }

                val payload = input.readBytes()
                return CompressedMessage(
                    model = SymbolModel.fromFrequencies(symbols, frequencies.toList()),
                    symbolCount = symbolCount,
                    payload = payload,
                    payloadBitLength = payload.size.toLong() * BITS_PER_BYTE,
                )
            } catch (e: EOFException) {
                throw IllegalArgumentException("Truncated compressed message", e)
            } finally {
                input.close()
            }
        }
    }
}

private val MAGIC = byteArrayOf(0x41, 0x43, 0x50, 0x31) // "ACP1"
private const val FORMAT_VERSION = 1
private const val MIN_HEADER_BYTES = 13
private const val MAX_SYMBOLS = 4096
private const val MAX_SYMBOL_BYTES = 256
private const val BITS_PER_BYTE = 8L

/** Compresses and decompresses streams of symbols with a static [SymbolModel]. */
object ArithmeticCodec {
    fun compress(input: List<String>, model: SymbolModel): CompressedMessage {
        val encoder = ArithmeticEncoder(model)
        input.forEach { encoder.encodeSymbol(it) }
        val payload = encoder.finish()
        return CompressedMessage(model, input.size, payload, encoder.bitLength)
    }

    fun decompress(message: CompressedMessage): List<String> {
        val decoder = ArithmeticDecoder(message.model, message.payload)
        return List(message.symbolCount) { decoder.decodeSymbol() }
    }

    /** Compresses [text] as a stream of single-character symbols. */
    fun compressText(text: String, model: SymbolModel): CompressedMessage =
        compress(text.map { it.toString() }, model)

    /** Decompresses a message produced by [compressText]. */
    fun decompressText(message: CompressedMessage): String =
        decompress(message).joinToString(separator = "") { symbol ->
            require(symbol.length == 1) {
                "Symbol '$symbol' cannot be represented as a single character"
            }
            symbol
        }
}

/** Size accounting for a compressed message, measured against the model's entropy bound. */
class CompressionReport private constructor(
    val inputSymbols: Int,
    val entropyBitsPerSymbol: Double,
    val payloadBitLength: Long,
    val payloadBytes: Int,
    val headerBytes: Int,
    val totalBytes: Int,
) {
    /** Lower bound of the payload size in bits: `symbols * entropy`. */
    val idealPayloadBits: Double get() = inputSymbols * entropyBitsPerSymbol

    /**
     * Bits spent above the entropy bound (rounding + the coder's finishing bits). The bound is an
     * average over the model, so a single sequence can end up a few bits below it (negative value).
     */
    val overheadBits: Double get() = payloadBitLength - idealPayloadBits

    /** Naive baseline used for the ratio: one byte per symbol. */
    val rawBytes: Int get() = inputSymbols

    val bitsPerSymbol: Double
        get() = if (inputSymbols == 0) 0.0 else payloadBitLength.toDouble() / inputSymbols

    val compressionRatio: Double
        get() = if (totalBytes == 0) 1.0 else rawBytes.toDouble() / totalBytes

    companion object {
        fun measure(message: CompressedMessage): CompressionReport {
            val totalBytes = message.toByteArray().size
            return CompressionReport(
                inputSymbols = message.symbolCount,
                entropyBitsPerSymbol = message.model.entropyBitsPerSymbol(),
                payloadBitLength = message.payloadBitLength,
                payloadBytes = message.payload.size,
                headerBytes = totalBytes - message.payload.size,
                totalBytes = totalBytes,
            )
        }
    }
}
