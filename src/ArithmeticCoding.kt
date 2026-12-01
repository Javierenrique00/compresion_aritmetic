import java.io.ByteArrayOutputStream

/**
 * Classic arithmetic coder.
 *
 * The encoder keeps the interval `[low, high]` of the current message and narrows it with every
 * symbol, using the symbol's cumulative frequencies. Renormalisation (the E1/E2/E3 conditions)
 * emits bits as soon as the interval is fully inside the lower half, the upper half or the middle
 * quarter, so only a 32-bit window has to be kept in memory.
 *
 * All interval arithmetic is done in [Long] with 32-bit precision and frequencies below 2^16, so the
 * largest product is 2^48 and cannot overflow.
 */
class ArithmeticEncoder(private val model: SymbolModel) {
    private var low = 0L
    private var high = MAX_CODE
    private var pendingBits = 0
    private val writer = BitWriter()

    /** Number of meaningful bits produced so far, including the finishing bits after [finish]. */
    val bitLength: Long get() = writer.bitLength

    fun encodeSymbol(symbol: String) {
        encodeIndex(model.indexOf(symbol))
    }

    fun encodeIndex(index: Int) {
        require(index in 0 until model.size) {
            "Symbol index $index is outside of 0..${model.size - 1}"
        }

        val range = high - low + 1
        val total = model.total.toLong()
        high = low + range * model.high(index) / total - 1
        low += range * model.low(index) / total
        renormalize()
    }

    /** Flushes the remaining interval information and returns the packed payload bytes. */
    fun finish(): ByteArray {
        pendingBits++
        if (low < QUARTER) {
            writer.writeBit(0)
            writePendingBits(0)
        } else {
            writer.writeBit(1)
            writePendingBits(1)
        }
        pendingBits = 0
        return writer.finish()
    }

    private fun renormalize() {
        while (true) {
            when {
                high < HALF -> {
                    writer.writeBit(0)
                    writePendingBits(0)
                }

                low >= HALF -> {
                    writer.writeBit(1)
                    writePendingBits(1)
                    low -= HALF
                    high -= HALF
                }

                low >= QUARTER && high < THREE_QUARTERS -> {
                    // E3: the interval straddles the middle; remember the bit that will follow.
                    pendingBits++
                    low -= QUARTER
                    high -= QUARTER
                }

                else -> return
            }
            low = low shl 1
            high = (high shl 1) or 1L
        }
    }

    /** Emits [pendingBits] bits, all opposite to the [bit] that was just written. */
    private fun writePendingBits(bit: Int) {
        repeat(pendingBits) { writer.writeBit(1 - bit) }
        pendingBits = 0
    }
}

/** Mirror of [ArithmeticEncoder]: rebuilds the interval and reads exactly as many bits as were written. */
class ArithmeticDecoder(private val model: SymbolModel, payload: ByteArray) {
    private val reader = BitReader(payload)
    private var low = 0L
    private var high = MAX_CODE
    private var code = 0L

    init {
        repeat(PRECISION_BITS) {
            code = (code shl 1) or reader.readBit().toLong()
        }
    }

    fun decodeIndex(): Int {
        val range = high - low + 1
        val total = model.total.toLong()
        val scaled = (((code - low + 1) * total - 1) / range).toInt()
        val index = model.findIndexFor(scaled)

        high = low + range * model.high(index) / total - 1
        low += range * model.low(index) / total
        renormalize()
        return index
    }

    fun decodeSymbol(): String = model.symbolAt(decodeIndex())

    private fun renormalize() {
        while (true) {
            when {
                high < HALF -> Unit

                low >= HALF -> {
                    code -= HALF
                    low -= HALF
                    high -= HALF
                }

                low >= QUARTER && high < THREE_QUARTERS -> {
                    code -= QUARTER
                    low -= QUARTER
                    high -= QUARTER
                }

                else -> return
            }
            low = low shl 1
            high = (high shl 1) or 1L
            code = (code shl 1) or reader.readBit().toLong()
        }
    }
}

/** Writes bits most significant bit first and zero-pads the last byte. */
internal class BitWriter {
    private val bytes = ByteArrayOutputStream()
    private var currentByte = 0
    private var bitsInCurrentByte = 0

    var bitLength: Long = 0
        private set

    fun writeBit(bit: Int) {
        currentByte = (currentByte shl 1) or (bit and 1)
        bitsInCurrentByte++
        bitLength++
        if (bitsInCurrentByte == BITS_PER_BYTE) flushByte()
    }

    fun finish(): ByteArray {
        if (bitsInCurrentByte > 0) {
            currentByte = currentByte shl (BITS_PER_BYTE - bitsInCurrentByte)
            bitsInCurrentByte = BITS_PER_BYTE
            flushByte()
        }
        return bytes.toByteArray()
    }

    private fun flushByte() {
        bytes.write(currentByte)
        currentByte = 0
        bitsInCurrentByte = 0
    }
}

/** Reads bits most significant bit first; reads past the end return 0 (padding tolerance). */
internal class BitReader(private val bytes: ByteArray) {
    private var position = 0L

    fun readBit(): Int {
        val bitIndex = position
        position++
        if (bitIndex >= bytes.size.toLong() * BITS_PER_BYTE) return 0
        val byte = bytes[(bitIndex ushr 3).toInt()].toInt() and 0xFF
        return (byte ushr (7 - (bitIndex and 7L).toInt())) and 1
    }
}

private const val PRECISION_BITS = 32
private const val BITS_PER_BYTE = 8
private const val FULL = 1L shl PRECISION_BITS
private const val MAX_CODE = FULL - 1
private const val HALF = FULL ushr 1
private const val QUARTER = HALF ushr 1
private const val THREE_QUARTERS = QUARTER * 3
