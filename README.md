# Arithmetic coding prototype

A small, dependency-free Kotlin prototype of **static arithmetic coding**: an input stream is
generated from a model (an alphabet plus probabilities), compressed into a self-contained byte
message, and decompressed back into exactly the same stream.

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

The demo prints the model, the generated input, the compressed size, the entropy bound and the
round-trip verification:

```
=== Arithmetic coding prototype ====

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
```

### Options

Program arguments go after `--`:

```bash
./kotlin run -- --symbols A,B,C --weights 1,1,1 --length 500 --seed 42
./kotlin run -- --symbols 0,1 --weights 9,1 --length 5000
./kotlin run -- --symbols a,b,c,d --probabilities 0.4,0.3,0.2,0.1
./kotlin run -- --text ABRACADABRA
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

## Tests

```bash
./kotlin test
```

The suite covers the 1/3 example, entropy-bound efficiency (payload within 16 bits of
`n * log2 3`), skewed distributions compressing below 1 bit/symbol, single-symbol and empty inputs,
text and Unicode symbols, deterministic fuzzing across seeds/lengths, header round trips, malformed
containers, argument parsing and the size report.

The `entropy bound` printed by the demo is the average cost of the model, so a single stream can
land a few bits below it (the report then shows a small negative "coding overhead"); for example,
a 9/10 model generated 5000 symbols into 2276 payload bits versus a 2345-bit bound, because that
particular stream happened to contain more `0`s than the average.

## Limitations

This is a prototype focused on clarity, not throughput:

- **Static model.** Probabilities are fixed per message; adaptive modelling is a natural next step.
- **Header cost.** The model is stored in every message (~34 bytes for three 1-character symbols),
  which dominates for very short inputs. The report separates header and payload sizes.
- **Baseline.** The ratio compares against one byte per symbol, a naive text-style baseline, not
  against an optimal fixed-width code for the alphabet.
- No integrity check (checksum/CRC) and no support for streaming or partial decoding.


