# Arithmetic coding prototype

A small, dependency-free Kotlin prototype of **static arithmetic coding**, with a **Huffman** coder
next to it for comparison: an input stream is generated from a model (an alphabet plus
probabilities), compressed into a self-contained byte message by both codecs, decompressed back into
exactly the same stream, and the two results are compared.

The default demo builds the reference example: three symbols with weight 1 each, i.e. a probability
of **1/3 per symbol**.

## Requirements

- The bundled `./kotlin` wrapper (Kotlin Toolchain 0.14.x). The first run downloads the toolchain.
- A JDK: the wrapper expects JDK 25 by default. If `JAVA_HOME` is not set, run the commands with
  `JAVA_HOME` pointing at a JDK 25 (or configure another version in `module.yaml`).

## Run the demo

```bash
./kotlin run                      # three symbols, 1/3 each, 500 generated symbols
./kotlin test                     # unit tests
```

The demo prints the model, the generated input, the compressed size of both codecs, the entropy
bound and the round-trip verification:

```
=== Arithmetic coding prototype ===

Model: 3 symbols, total frequency 65536
  symbol   weight   probability    frequency  interval
  A        1        1/3            21846      [0, 21846)
  B        1        1/3            21845      [21846, 43691)
  C        1        1/3            21845      [43691, 65536)
Entropy: 1.5850 bits/symbol

Input: 500 symbols (generated with seed 42)
  ACACABAABABCBABBCBAABBCBCCACBACABBCBCBBBCCCBACCCBAACAABCBCACBCBA ...

Compressed size:
  header           34 bytes
  payload          100 bytes (793 bits, 1.5860 bits/symbol)
  total            134 bytes
  entropy bound    792.5 bits (1.5850 bits/symbol)
  coding overhead  0.5 bits
  naive baseline   500 bytes (1 byte per symbol)
  ratio            3.73x (naive baseline / compressed total)

Serialised message: 134 bytes, decoding those bytes again: OK
Round trip OK: 500/500 symbols match the input

Huffman coding (same input, same static model):
  code lengths     A=1, B=2, C=2
  average length   1.6667 bits/symbol (entropy 1.5850, redundancy 0.0817)

Compressed size (Huffman):
  header           34 bytes
  payload          105 bytes (836 bits, 1.6720 bits/symbol)
  total            139 bytes
  entropy bound    792.5 bits (1.5850 bits/symbol)
  coding overhead  43.5 bits
  naive baseline   500 bytes (1 byte per symbol)
  ratio            3.60x (naive baseline / compressed total)

Comparison: arithmetic vs Huffman (same input)
  metric               arithmetic     huffman
  payload bits         793            836
  payload bytes        100            105
  bits/symbol          1.5860         1.6720
  header bytes         34             34
  total bytes          134            139
  compression ratio    3.73x          3.60x
  overhead vs entropy  0.5 bits       43.5 bits
  => arithmetic payload is 43 bits (5.1%) smaller

Huffman round trip OK: 500/500 symbols match the input
```

### Options

Program arguments go after `--`:

```bash
./kotlin run -- --symbols A,B,C --weights 1,1,1 --length 500 --seed 42
./kotlin run -- --symbols 0,1 --weights 9,1 --length 5000
./kotlin run -- --symbols a,b,c,d --probabilities 0.4,0.3,0.2,0.1
./kotlin run -- --text ABRACADABRA
./kotlin run -- --no-huffman
./kotlin run -- --help
```

| Option | Default | Meaning |
| --- | --- | --- |
| `--symbols A,B,C` | `A,B,C` | Alphabet, comma separated |
| `--weights 1,1,1` | all weights `1` | Relative integer weights (scaled to the model total) |
| `--probabilities .5,.3,.2` | – | Relative probabilities, normalised internally |
| `--length N` | `500` | Number of symbols generated from the model |
| `--seed S` | `42` | Seed of the generated stream |
| `--text TEXT` | – | Compress this text instead of a generated stream |
| `--total T` | `65536` | Total frequency of the static model (max `65536`) |
| `--no-huffman` | off | Skip the Huffman coder and print the arithmetic result only |

Without `--symbols`, text mode derives the alphabet from the distinct characters of the text.
`--weights` and `--probabilities` are mutually exclusive.

## API

```kotlin
// 1. Describe the model: three symbols with probability 1/3 each.
val model = SymbolModel.fromWeights(listOf("A", "B", "C"), listOf(1, 1, 1))
// or: SymbolModel.fromProbabilities(listOf("A", "B", "C"), listOf(1.0 / 3, 1.0 / 3, 1.0 / 3))

// 2. Compress a stream of symbols (here generated from the model itself).
val input = InputGenerator.generate(model, length = 1000, seed = 42)
val message = ArithmeticCodec.compress(input, model)

// 3. Serialise, then decompress from the bytes: the header carries the model, so no side data is
//    needed.
val restored = CompressedMessage.fromByteArray(message.toByteArray())
val output = ArithmeticCodec.decompress(restored)

check(output == input)
```

Text helpers are available for single-character alphabets:

```kotlin
val textModel = SymbolModel.fromWeights(listOf("A", "B"), listOf(3, 1))
val compressed = ArithmeticCodec.compressText("ABABABBA", textModel)
val text = ArithmeticCodec.decompressText(compressed)
```

The Huffman coder mirrors the same API and takes the **same** model and input:

```kotlin
val table = HuffmanCodeTable.from(model)         // deterministic, reusable
val huffman = HuffmanCodec.compress(input, model, table)
val decoded = HuffmanCodec.decompress(HuffmanMessage.fromByteArray(huffman.toByteArray()))

// Compare both codecs on that very stream.
val comparison = CodecComparison(
    CompressionReport.measure(message),
    HuffmanReport.measure(huffman),
)
println("arithmetic - huffman = ${comparison.payloadBitDelta} bits, winner ${comparison.winner}")
```

## How it works

**Model.** Probabilities are stored as integer frequencies summing to `total` (65536 by default).
Weights such as `1,1,1` are scaled with Hamilton (largest remainder) rounding, so every symbol keeps
at least one unit and the table adds up exactly: `65536 / 3` gives `[21846, 21845, 21845]`.

**Encoding.** The encoder maintains an interval `[low, high]` inside `[0, 2^32)`. For each symbol
with cumulative bounds `cumLow`/`cumHigh` and model total `T`:

```
range = high - low + 1
high  = low + range * cumHigh / T - 1
low   = low + range * cumLow  / T
```

The interval is then renormalised (the classic E1/E2/E3 conditions) and bits are emitted whenever it
lies in the lower half, the upper half, or the middle quarter of the code space. Since `T <= 2^16`,
every product stays below `2^48` and cannot overflow a `Long`.

**Decoding.** The decoder mirrors the same interval updates. It reads 32 bits, derives
`scaled = ((code - low + 1) * T - 1) / range`, finds the symbol owning that cumulative value by
binary search, and shifts one new bit in per renormalisation step. Because the number of symbols is
stored in the header, no end-of-stream marker is needed; bits past the payload read as `0`.

**Message format** (all integers big-endian):

```
 0  magic "ACP1"                                        4 bytes
 4  format version = 1                                  1 byte
 5  symbolCount                                         4 bytes
 9  symbol table size                                   4 bytes
13  per symbol: 2-byte UTF-8 length, UTF-8 bytes, 4-byte frequency
    arithmetic-coded payload
```

`CompressedMessage.fromByteArray` validates the magic, version, sizes and frequency table, and
throws `IllegalArgumentException` for malformed input.

## Comparison with Huffman

Both codecs are fed the **same** stream and the **same** `SymbolModel`, so the numbers isolate the
coding scheme. The Huffman side builds its tree from the model's integer frequencies with a
deterministic tie-break (weight first, insertion order next), reads the codes straight off the tree
(left = `0`, right = `1`) and **rebuilds** that tree from the frequencies in the header when
decoding. The header therefore costs exactly the same bytes as the arithmetic one and only the
payload differs. The magic number differs (`ACH1` vs `ACP1`), so the two containers can never be
decoded as each other.

**Theory.** A prefix code spends a whole number of bits per symbol, so its average length `L̄`
satisfies `H <= L̄ < H + 1`: the redundancy is never negative but is bounded by one bit per symbol.
Arithmetic coding spends `-log2 p` bits per symbol and approaches `H` directly, paying only a couple
of finishing bits per message. The demo makes the difference visible:

| Model | Entropy | Huffman lengths | Huffman `L̄` | Redundancy | Observed payload |
| --- | --- | --- | --- | --- | --- |
| `A,B,C` = 1/1/1 | 1.5850 | `1,2,2` | 1.6667 | 0.0817 | 500 symbols: 793 vs 836 bits |
| `0,1` = 9/1 | 0.4690 | `1,1` | 1.0000 | 0.5310 | 5000 symbols: 2276 vs 5000 bits |
| `0.4,0.2,0.2,0.2` | 1.9219 | `1,3,3,2` | 2.0000 | 0.0781 | Huffman wins on a stream of only `a` |
| `1000,1,1` | 0.0005 | `1,2,2` | 1.0000 | 0.9995 | — |
| single symbol `X` | 0.0000 | `0` | 0.0000 | 0.0000 | neither spends payload bits |

Two-symbol alphabets are the clearest case: `{0.9, 0.1}` cannot be coded in less than one bit per
symbol by any prefix code, so Huffman pays 0.531 bits/symbol above the entropy while the arithmetic
coder tracks `0.4690` and uses less than half the payload (285 vs 625 bytes for 5000 symbols).

The comparison is *per stream*, though: a Huffman code may give the most probable symbol a code
**shorter** than its self-information, so a stream dominated by that symbol can be cheaper as a
prefix code. `--text ABRACADABRA` is a small example (Huffman 25 bits, arithmetic 27 bits), and the
test suite pins that case down explicitly.

## Tests

```bash
./kotlin test
```

The suite covers the 1/3 example, entropy-bound efficiency (payload within 16 bits of
`n * log2 3`), skewed distributions compressing below 1 bit/symbol, single-symbol and empty inputs,
text and Unicode symbols, deterministic fuzzing across seeds/lengths, header round trips, malformed
containers, argument parsing and the size report.

For the Huffman side it checks the code lengths against hand-computed trees, prefix-freeness of every
pair of codes, the Kraft sum, `H <= L̄ < H + 1` for five models, round trips (uniform, skewed, single
symbol, empty, text and Unicode alphabets), the deterministic rebuild of the table from the header,
malformed containers, that an `ACP1` message cannot be read as `ACH1`, and the comparison itself —
including a stream on which the prefix code wins.

The `entropy bound` printed by the demo is the average cost of the model, so a single stream can
land a few bits below it (the report then shows a small negative "coding overhead"); for example,
a 9/10 model generated 5000 symbols into 2276 payload bits versus a 2345-bit bound, because that
particular stream happened to contain more `0`s than the average.

## Limitations

This is a prototype focused on clarity, not throughput:

- **Static model.** Probabilities are fixed per message; adaptive modelling is a natural next step.
  Both codecs use the same table, so the comparison measures the coding scheme, not the modelling: a
  data-driven Huffman tree built from the input's own counts is not implemented.
- **Header cost.** The model is stored in every message (~34 bytes for three 1-character symbols),
  which dominates for very short inputs. The report separates header and payload sizes.
- **Huffman table rebuilt from the header.** Code lengths are not stored, so both sides must build
  the tree the same way. That is guaranteed here because it is the same deterministic function; a
  production format would serialise the lengths (+2 bytes per symbol) instead.
- **Long codes.** Fibonacci-like weights maximise the tree depth, but the integer table bounds it: the
  Fibonacci bound keeps the longest code at about 22 bits for a total frequency of 65536, so codes are
  written bit by bit without needing a wide accumulator.
- **Baseline.** The ratio compares against one byte per symbol, a naive text-style baseline, not
  against an optimal fixed-width code for the alphabet.
- No integrity check (checksum/CRC) and no support for streaming or partial decoding.


