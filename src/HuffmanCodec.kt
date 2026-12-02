import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.util.PriorityQueue
import kotlin.math.pow

/**
 * A compressed Huffman-coded message.
 *
 * The message is self-contained: it carries the static model (symbols + scaled frequencies) and the
 * number of symbols next to the coded payload, so decompression only needs these bytes. The code
 * table itself is not stored: both sides rebuild the same deterministic tree from the frequencies in
 * the header, which keeps the header the same size as the one of [CompressedMessage] so that the
 * arithmetic/Huffman comparison differs only in the payload.
 */
class HuffmanMessage(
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
     * Serialises the message. The layout is identical to [CompressedMessage], only the magic differs:
     * ```
     *  0  magic "ACH1"                                        4 bytes
     *  4  format version = 1                                  1 byte
     *  5  symbolCount                                         4 bytes
     *  9  symbol table size                                   4 bytes
     * 13  per symbol: 2-byte UTF-8 length, UTF-8 bytes, 4-byte frequency
     *     Huffman-coded payload
     * ```
     */
    fun toByteArray(): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { output ->
            output.write(HUFFMAN_MAGIC)
            output.writeByte(HUFFMAN_FORMAT_VERSION)
            output.writeInt(symbolCount)
            output.writeInt(model.size)
            model.symbols.forEachIndexed { index, symbol ->
                val symbolBytes = symbol.toByteArray(Charsets.UTF_8)
                require(symbolBytes.size <= HUFFMAN_MAX_SYMBOL_BYTES) {
                    "Symbol '$symbol' is too long (max $HUFFMAN_MAX_SYMBOL_BYTES UTF-8 bytes)"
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
        fun fromByteArray(bytes: ByteArray): HuffmanMessage {
            require(bytes.size >= HUFFMAN_MIN_HEADER_BYTES) {
                "A compressed message needs at least $HUFFMAN_MIN_HEADER_BYTES header bytes, " +
                        "but got ${bytes.size}"
            }
            val input = DataInputStream(ByteArrayInputStream(bytes))
            try {
                val magic = ByteArray(HUFFMAN_MAGIC.size)
                input.readFully(magic)
                require(magic.contentEquals(HUFFMAN_MAGIC)) {
                    "Not a Huffman-coded message: unexpected magic number"
                }
                val version = input.readUnsignedByte()
                require(version == HUFFMAN_FORMAT_VERSION) { "Unsupported format version $version" }
                val symbolCount = input.readInt()
                require(symbolCount >= 0) { "Invalid symbol count $symbolCount" }
                val tableSize = input.readInt()
                require(tableSize in 1..HUFFMAN_MAX_SYMBOLS) { "Invalid symbol table size $tableSize" }

                val symbols = ArrayList<String>(tableSize)
                val frequencies = IntArray(tableSize)
                repeat(tableSize) { index ->
                    val symbolLength = input.readUnsignedShort()
                    require(symbolLength in 1..HUFFMAN_MAX_SYMBOL_BYTES) {
                        "Invalid symbol length $symbolLength for symbol ${index + 1}"
                    }
                    val symbolBytes = ByteArray(symbolLength)
                    input.readFully(symbolBytes)
                    symbols += String(symbolBytes, Charsets.UTF_8)
                    frequencies[index] = input.readInt()
                }

                val payload = input.readBytes()
                return HuffmanMessage(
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

/**
 * Static Huffman code for a [SymbolModel].
 *
 * Code lengths come from a Huffman tree built on the model's integer frequencies. The tree is built
 * deterministically (weights first, insertion order breaks ties) and the codes are read straight off
 * it (left edge = 0, right edge = 1), so two tables built from the same model are always identical.
 * That invariant is what lets [HuffmanMessage] store only the frequencies.
 */
class HuffmanCodeTable internal constructor(
    val symbols: List<String>,
    internal val codes: Array<IntArray>,
    private val lengths: IntArray,
    private val tree: HuffmanTree,
) {
    init {
        require(symbols.isNotEmpty()) { "The alphabet must contain at least one symbol" }
        require(codes.size == symbols.size) {
            "Expected ${symbols.size} codes but got ${codes.size}"
        }
        require(lengths.size == symbols.size) {
            "Expected ${symbols.size} code lengths but got ${lengths.size}"
        }
    }

    val size: Int get() = symbols.size

    fun symbolAt(index: Int): String = symbols[index]

    /** Length of the code of [index] in bits; 0 for a single-symbol alphabet. */
    fun length(index: Int): Int = lengths[index]

    /** Copy of the code of [index], most significant bit first. */
    fun codeBits(index: Int): IntArray = codes[index].copyOf()

    /** The code of [index] as `0`/`1` characters, e.g. `"10"`; empty for a single symbol. */
    fun codeString(index: Int): String =
        buildString(lengths[index]) {
            codes[index].forEach { bit -> append(if (bit == 0) '0' else '1') }
        }

    /** Average code length in bits per symbol under the probabilities of [model]. */
    fun expectedBitsPerSymbol(model: SymbolModel): Double {
        require(model.size == size) {
            "The model has ${model.size} symbols but the table has $size"
        }
        var expected = 0.0
        for (index in 0 until size) {
            expected += model.probability(index) * lengths[index]
        }
        return expected
    }

    /** Kraft sum `sum(2^-length)`: exactly 1 for a complete prefix code. */
    fun kraftSum(): Double = lengths.sumOf { 2.0.pow(-it.toDouble()) }

    internal fun decodeIndex(reader: BitReader): Int = tree.decode(reader)

    companion object {
        /** Builds the code table of [model]. Deterministic: the same model always gives the same table. */
        fun from(model: SymbolModel): HuffmanCodeTable {
            val tree = HuffmanTree.build(model)
            return HuffmanCodeTable(model.symbols, tree.codes, tree.lengths, tree)
        }
    }
}

/**
 * Huffman tree of a [SymbolModel].
 *
 * Leaves are the model indices; internal nodes are created by repeatedly merging the two lightest
 * subtrees. Ties are broken by node id and leaves get the lowest ids, so the shape only depends on
 * the frequency table.
 */
internal class HuffmanTree private constructor(
    private val leftChild: IntArray,
    private val rightChild: IntArray,
    private val symbolOf: IntArray,
    private val root: Int,
    val lengths: IntArray,
    val codes: Array<IntArray>,
) {
    /** Reads bits until it reaches a leaf and returns its symbol index. */
    fun decode(reader: BitReader): Int {
        var node = root
        while (true) {
            val symbol = symbolOf[node]
            if (symbol >= 0) return symbol
            val next = if (reader.readBit() == 0) leftChild[node] else rightChild[node]
            require(next >= 0) { "Corrupt Huffman payload" }
            node = next
        }
    }

    private data class Frame(val node: Int, val depth: Int, val bit: Int)

    companion object {
        fun build(model: SymbolModel): HuffmanTree {
            val symbolCount = model.size
            val nodeCount = 2 * symbolCount - 1
            val weights = LongArray(nodeCount)
            val leftChild = IntArray(nodeCount) { -1 }
            val rightChild = IntArray(nodeCount) { -1 }
            val symbolOf = IntArray(nodeCount) { -1 }
            for (index in 0 until symbolCount) {
                weights[index] = model.frequency(index).toLong()
                symbolOf[index] = index
            }

            val queue = PriorityQueue(compareBy<Int>({ weights[it] }, { it }))
            for (index in 0 until symbolCount) queue.add(index)
            var nextNode = symbolCount
            while (queue.size > 1) {
                val first = queue.poll()
                val second = queue.poll()
                weights[nextNode] = weights[first] + weights[second]
                leftChild[nextNode] = first
                rightChild[nextNode] = second
                queue.add(nextNode)
                nextNode++
            }
            val root = queue.poll()

            val lengths = IntArray(symbolCount)
            val codes = Array(symbolCount) { IntArray(0) }
            // Iterative DFS with an explicit path buffer: the traversal does not depend on recursion.
            val path = IntArray(symbolCount)
            val stack = ArrayDeque<Frame>()
            stack.addLast(Frame(root, 0, 0))
            while (stack.isNotEmpty()) {
                val frame = stack.removeLast()
                if (frame.depth > 0) path[frame.depth - 1] = frame.bit
                val symbol = symbolOf[frame.node]
                if (symbol >= 0) {
                    lengths[symbol] = frame.depth
                    codes[symbol] = path.copyOfRange(0, frame.depth)
                } else {
                    stack.addLast(Frame(leftChild[frame.node], frame.depth + 1, 0))
                    stack.addLast(Frame(rightChild[frame.node], frame.depth + 1, 1))
                }
            }

            return HuffmanTree(leftChild, rightChild, symbolOf, root, lengths, codes)
        }
    }
}

/** Writes the codes of a [HuffmanCodeTable] bit by bit into a packed payload. */
private class HuffmanEncoder(private val table: HuffmanCodeTable) {
    private val writer = BitWriter()

    /** Number of meaningful bits produced so far. */
    val bitLength: Long get() = writer.bitLength

    fun encodeIndex(index: Int) {
        require(index in 0 until table.size) {
            "Symbol index $index is outside of 0..${table.size - 1}"
        }
        val bits = table.codes[index]
        for (bit in bits) writer.writeBit(bit)
    }

    fun finish(): ByteArray = writer.finish()
}

/** Compresses and decompresses streams of symbols with a static Huffman code. */
object HuffmanCodec {
    fun compress(
        input: List<String>,
        model: SymbolModel,
        table: HuffmanCodeTable = HuffmanCodeTable.from(model),
    ): HuffmanMessage {
        require(table.size == model.size) {
            "The code table has ${table.size} symbols but the model has ${model.size}"
        }
        val encoder = HuffmanEncoder(table)
        input.forEach { symbol -> encoder.encodeIndex(model.indexOf(symbol)) }
        val payload = encoder.finish()
        return HuffmanMessage(model, input.size, payload, encoder.bitLength)
    }

    fun decompress(message: HuffmanMessage): List<String> {
        val table = HuffmanCodeTable.from(message.model)
        val reader = BitReader(message.payload)
        return List(message.symbolCount) { table.symbolAt(table.decodeIndex(reader)) }
    }

    /** Compresses [text] as a stream of single-character symbols. */
    fun compressText(text: String, model: SymbolModel): HuffmanMessage =
        compress(text.map { it.toString() }, model)

    /** Decompresses a message produced by [compressText]. */
    fun decompressText(message: HuffmanMessage): String =
        decompress(message).joinToString(separator = "") { symbol ->
            require(symbol.length == 1) {
                "Symbol '$symbol' cannot be represented as a single character"
            }
            symbol
        }
}

/** Size accounting for a Huffman-coded message, measured against the model's entropy bound. */
class HuffmanReport private constructor(
    val inputSymbols: Int,
    val entropyBitsPerSymbol: Double,
    val expectedBitsPerSymbol: Double,
    val payloadBitLength: Long,
    val payloadBytes: Int,
    val headerBytes: Int,
    val totalBytes: Int,
) {
    /** Lower bound of the payload size in bits: `symbols * entropy`. */
    val idealPayloadBits: Double get() = inputSymbols * entropyBitsPerSymbol

    /** Payload size the code table predicts on average: `symbols * expectedBitsPerSymbol`. */
    val expectedPayloadBits: Double get() = inputSymbols * expectedBitsPerSymbol

    /** Gap between the average code length and the entropy, in bits per symbol. */
    val redundancyBitsPerSymbol: Double get() = expectedBitsPerSymbol - entropyBitsPerSymbol

    /**
     * Bits spent above the entropy bound. Unlike the arithmetic coder this is dominated by the
     * integer length penalty of the prefix code, so it grows with the input instead of staying at a
     * few finishing bits.
     */
    val overheadBits: Double get() = payloadBitLength - idealPayloadBits

    /** Naive baseline used for the ratio: one byte per symbol. */
    val rawBytes: Int get() = inputSymbols

    val bitsPerSymbol: Double
        get() = if (inputSymbols == 0) 0.0 else payloadBitLength.toDouble() / inputSymbols

    val compressionRatio: Double
        get() = if (totalBytes == 0) 1.0 else rawBytes.toDouble() / totalBytes

    companion object {
        fun measure(message: HuffmanMessage): HuffmanReport {
            val totalBytes = message.toByteArray().size
            val table = HuffmanCodeTable.from(message.model)
            return HuffmanReport(
                inputSymbols = message.symbolCount,
                entropyBitsPerSymbol = message.model.entropyBitsPerSymbol(),
                expectedBitsPerSymbol = table.expectedBitsPerSymbol(message.model),
                payloadBitLength = message.payloadBitLength,
                payloadBytes = message.payload.size,
                headerBytes = totalBytes - message.payload.size,
                totalBytes = totalBytes,
            )
        }
    }
}

private val HUFFMAN_MAGIC = byteArrayOf(0x41, 0x43, 0x48, 0x31) // "ACH1"
private const val HUFFMAN_FORMAT_VERSION = 1
private const val HUFFMAN_MIN_HEADER_BYTES = 13
private const val HUFFMAN_MAX_SYMBOLS = 4096
private const val HUFFMAN_MAX_SYMBOL_BYTES = 256
private const val BITS_PER_BYTE = 8L
