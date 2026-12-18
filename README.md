# Snappy decompression on the JVM: snappy-java, current compilers, pure Java

A JMH benchmark of single-threaded Snappy decompression (heap array to heap array) on real Parquet pages and on Snappy's own test files. It compares:

- **snappy-java** (xerial) as released, whose bundled Linux x86-64 library is built with GCC 4.8.3 ([xerial/snappy-java#785](https://github.com/xerial/snappy-java/issues/785));
- **snappy-java with its library rebuilt by a current GCC and a current clang.** Sources, Makefile and compiler flags are snappy-java's; only the compiler is new (see [Contenders](#contenders));
- **the same Snappy machine code called through FFM** instead of snappy-java's JNI wrapper;
- **three pure-Java decompressors:** aircompressor's, and two from this repository, one that needs no JVM flags and one that uses the incubating Vector API.

It came out of work on [Hardwood](https://github.com/hardwood-hq/hardwood), a Parquet reader for Java, whose Snappy pages currently go through snappy-java.

## Results

AMD Ryzen 9 9950X (Zen 5), Fedora 45 (kernel 7.3), Temurin 25.0.5.1, clock pinned at 4.30 GHz (boost off), one thread on one core. GB/s of uncompressed output, JMH mean over 5 one-second iterations, with the change against snappy-java on the same corpus in parentheses:

| corpus | snappy-java | snappy-java-gcc | snappy-java-clang | native-clang | aircompressor | java-plain | java-vector | java-vector-roomy |
|---|---|---|---|---|---|---|---|---|
| midjourney | 0.99 | 1.81 (+82.2%) | **2.34** (+135.5%) | **2.34** (+135.5%) | 0.78 (-21.7%) | 1.70 (+71.5%) | 1.97 (+98.2%) | 2.07 (+107.8%) |
| taxi | 1.35 | 2.12 (+57.5%) | **3.34** (+148.1%) | 3.33 (+147.5%) | 0.90 (-32.9%) | 1.68 (+25.0%) | 2.53 (+88.1%) | 2.61 (+93.7%) |
| urls | 1.52 | 2.49 (+64.4%) | **4.83** (+218.4%) | 4.78 (+215.1%) | 1.11 (-26.6%) | 1.39 (-8.2%) | 2.90 (+91.4%) | 3.05 (+101.0%) |
| html | 3.15 | 6.07 (+92.7%) | **7.41** (+135.3%) | 7.32 (+132.3%) | 3.01 (-4.4%) | 4.13 (+31.0%) | 4.07 (+29.1%) | 4.25 (+34.9%) |
| geo | 4.08 | 8.54 (+109.3%) | **10.45** (+156.2%) | 10.31 (+152.8%) | 3.82 (-6.3%) | 5.06 (+24.0%) | 4.76 (+16.7%) | 4.99 (+22.4%) |

`snappy-java-gcc` is built with GCC 16.2.1, `snappy-java-clang` and `native-clang` with clang 23.1.6. The raw JMH output is in [results/ryzen-9950x.json](results/ryzen-9950x.json). The clang builds and the Java decoders vary by about 1% between iterations. The two GCC builds, `snappy-java` and `snappy-java-gcc`, vary by 5–20%, so their error bars reach ±10–20% of the mean: at a fixed clock, their rate of branch mispredictions changes from one second to the next (between 4 and 20 million per second for `snappy-java-gcc` on midjourney), and throughput follows it.

- **snappy-java's bundled library is slower than every other native build.** Rebuilt from the same sources with GCC 16, snappy-java decodes 1.6–2.1× faster; with clang 23, 2.4–3.2× faster.
- **Calling the same machine code through FFM is not faster than through snappy-java's JNI wrapper:** `native-clang` is within 1.3% of `snappy-java-clang` on every corpus, inside the error bars. Both hand the heap arrays to native code without copying (JNI through `GetPrimitiveArrayCritical`, FFM through `Linker.Option.critical`), and each call decodes a whole page: on midjourney both run the same number of instructions and cycles per operation, within 0.3%.
- **aircompressor's pure-Java decoder is the slowest contender:** 22–33% behind snappy-java as shipped on midjourney, taxi and urls, 4–6% on html and geo.
- **`java-plain` is ahead of snappy-java as shipped** on every corpus except urls (−8%), but behind both rebuilds.
- **`java-vector` is ahead of the GCC 16 rebuild on midjourney, taxi and urls** (9%, 19% and 17%), and well behind it on html and geo; against the clang rebuild it reaches 0.46–0.84×. On the text-like test files (html, geo), `java-plain` is faster.
- **Decoding into a destination with room for the input (`-roomy`) saves the final copy:** 3–5% on every corpus.

## Contenders

| name | what it is |
|---|---|
| `snappy-java` | `Snappy.uncompress(byte[], …)` from snappy-java 1.1.10.12, JNI into the library it bundles for this platform |
| `snappy-java-gcc`, `snappy-java-clang` | the same calls, with snappy-java's library replaced (`-Dorg.xerial.snappy.lib.path`) by one that [`native/build.sh`](native/build.sh) builds from snappy-java's v1.1.10.12 sources with GCC or clang. The benchmark fails unless the JVM has mapped the rebuilt library |
| `native-clang` | the Snappy object files of the `snappy-java-clang` build, linked with a one-function shim ([`native/hwsnappy.cc`](native/hwsnappy.cc)) instead of snappy-java's JNI code, and called through FFM with `Linker.Option.critical`, straight on the heap arrays |
| `aircompressor` | `SnappyJavaDecompressor` from aircompressor 3.17 (`io.airlift:aircompressor-v3`), its pure-Java decoder, which reads and writes through `sun.misc.Unsafe` |
| `java-plain` | [`PlainJavaDecompressor`](src/main/java/dev/morling/snappybench/PlainJavaDecompressor.java): one element at a time, fixed 8/16-byte moves for short elements, the next element's position computed by arithmetic, a fully checked general path for the rest. No flags needed |
| `java-vector` | [`VectorJavaDecompressor`](src/main/java/dev/morling/snappybench/VectorJavaDecompressor.java), decoding into an array of exactly the uncompressed size (its output is copied there from an internal buffer) |
| `java-vector-roomy` | the same, decoding into an array with room for the compressed input as well, which saves that copy |

The rebuilt libraries change only the compiler. They are built with snappy-java's own Makefile (`make native-nocmake`, its Linux x86-64 target) from its sources, with its compiler flags (`-O2 -fPIC -fvisibility=hidden -std=c++11`) and its checked-in `config.h`. They compile against the glibc 2.17 and the GCC 10 C++ runtime of the manylinux2014 image, linked statically as snappy-java links its own, so they need only libc and libm, and glibc 2.14 or later: no more than snappy-java's aarch64 library already needs (2.17). `native-clang`'s shim is compiled, linked and stripped with the same commands. The build script fails if a library needs more.

`java-vector` makes two passes over each block:
1. **A SIMD pass** computes, for every input byte, how far the next element would be if one started there.
2. **The decode pass** follows that table (`r += adv[r]`, one load and one add per element) and decodes each element without branching on its kind. This follows Snappy's own `DecompressBranchless`: one 64-bit table entry per tag yields `length − offset` in one subtraction, one sign test covers every check, and the source (input for a literal, earlier output for a copy) is selected with masks.

Literals and copies must come from the same array for that select to work, so the block is decoded in one array laid out as output, then input. Each element moves a fixed 16 bytes (`-p vectorWidth=32` for 32, which needs 256-bit vectors).

## Corpora

| corpus | blocks | uncompressed | what |
|---|---|---|---|
| midjourney | 27 | 23.7 MiB | the INT64 column `size` of three files of the Hugging Face dataset [vivym/midjourney-messages](https://huggingface.co/datasets/vivym/midjourney-messages), as published (Snappy pages written by PyArrow). Almost every element is a 1–3-byte literal followed by a 5–7-byte copy |
| taxi | 3,604 | 87.1 MiB | every page of the [NYC TLC](https://www.nyc.gov/site/tlc/about/tlc-trip-record-data.page) yellow-taxi file for January 2025, rewritten as Snappy by PyArrow 24.0.0. Short literals and copies in an irregular order |
| urls, html, geo | 1 each | 0.7, 0.1, 0.1 MiB | Snappy's own [`testdata`](https://github.com/google/snappy/tree/1.1.10/testdata) files `urls.10K`, `html` and `geo.protodata`, compressed with snappy-java |

Nothing is checked in. `fixtures/fetch.sh` downloads the source files (about 530 MB) and checks their SHA-256 against the ones measured here.

## Running it

Prerequisites: JDK 25 (`java` on the `PATH`), Python 3.10–3.14 (PyArrow 24.0.0 has no wheels for later versions), and Podman or Docker for the native builds.

```sh
fixtures/fetch.sh                                  # or: fixtures/fetch.sh testdata   (1 MB only)
python3 -m venv .venv && .venv/bin/pip install -r fixtures/requirements.txt
PYTHON=.venv/bin/python fixtures/make_corpora.sh   # builds the jar too
native/build.sh                                    # optional, Linux x86-64: the rebuilt and FFM libraries
./run.sh                                           # about 7 minutes for all 40 combinations
```

- **`run.sh`** runs every decompressor available (the rebuilt and native ones only once built) on every corpus that exists, then prints the table above from `results.json`. Extra arguments go to JMH: `./run.sh -p corpus=taxi,urls`, `./run.sh -p decompressor=java-vector -p vectorWidth=32`, `./run.sh -prof perfnorm`. It doesn't pin anything itself: the table above was measured with the clock pinned to 4.30 GHz and `taskset -c 4 ./run.sh`, which keeps the benchmark on one core.
- **`native/build.sh`** compiles in a Fedora 45 container, against glibc and a C++ runtime it extracts from the manylinux2014 image (`dockcross/manylinux2014-x64`, pinned). Linux x86-64 only; elsewhere, `run.sh` runs the contenders that need no native build.
- **`scripts/chart.py results.json corpora chart.svg`** draws each contender's speed-up over snappy-java as shipped, as an SVG and, with `rsvg-convert` on the `PATH`, a PNG.
- **`./mvnw test`** runs the fuzz test: 1,500 random blocks of five kinds, plus 30,000 corrupted or truncated ones, against snappy-java. Before timing anything, the benchmark itself checks every decompressor's output against snappy-java's, or against `java-plain`'s for the rebuilt-library contenders: one JVM can load only one snappy-java library.

Each JMH configuration is one fork with 4 warm-up and 5 measurement iterations of one second. That was enough for C2 to settle every contender on the machine above.

## Other machines

Measured with an earlier, hand-rolled harness, so the numbers aren't directly comparable with the table above:

- **Intel N300** (Gracemont E-cores, AVX2, pinned at 1.5 GHz): `java-vector` was the fastest Java contender on every corpus, and ahead of the clang build on midjourney (and on taxi at width 32).
- **Apple Silicon** (Linux container): `java-vector` was the fastest Java contender only on taxi. `java-plain` was fastest on html, and branchy variants not included here won on midjourney and urls. A 32-byte width runs 5–8× slower there, because NEON vectors are 128 bits and the Vector API falls back to plain Java for wider species. Snappy built with current GCC or clang is 1.4–1.9× faster than snappy-java's aarch64 library, which is built with GCC 8.5.

## What didn't help

Measured, on the way to `java-vector` (Ryzen unless noted):

| attempt | outcome |
|---|---|
| `sun.misc.Unsafe` instead of checked access | 0–9%; range checks and spills weren't what limited the loop |
| the Graal JIT | 7–16% faster on predictable data, slower on branch-free code |
| decoding two pages interleaved in one loop | helps a latency-bound branchy loop (up to clang's speed on midjourney), but not `java-vector`, which is limited by issue width |
| one pass with Snappy's next-tag preload instead of the SIMD pass | 3–25% slower |
| a SIMD pass that decodes every element completely | 5–18% slower; the extra pass work cancels what the decode pass saves |
| running the SIMD pass in cache-sized blocks | 1–7% slower; both passes stream sequentially and prefetch well |
| a plain-Java pass auto-vectorized by C2 instead of the Vector API | works, but only when both arrays use the same index, and costs 6–15% |

## License

Apache License 2.0, see [LICENSE](LICENSE). The data comes from its publishers under their own terms: the Hugging Face dataset, NYC TLC trip records, and Snappy's test files (BSD 3-Clause).
