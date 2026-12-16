# Snappy decompression on the JVM: snappy-java, current compilers, pure Java

A JMH benchmark of single-threaded Snappy decompression (heap array to heap array) on real Parquet pages and on Snappy's own test files. It compares:

- **snappy-java** (xerial) as released, whose bundled Linux x86-64 library is built with GCC 4.8.3 ([xerial/snappy-java#785](https://github.com/xerial/snappy-java/issues/785));
- **the same Snappy 1.1.10 built with a current GCC and a current clang**, behind a one-function shim called through FFM. This is Snappy itself, not snappy-java's JNI library rebuilt (see [Contenders](#contenders));
- **two pure-Java decompressors:** one that needs no JVM flags, and one that uses the incubating Vector API.

It came out of work on [Hardwood](https://github.com/hardwood-hq/hardwood), a Parquet reader for Java, whose Snappy pages currently go through snappy-java.

## Results

AMD Ryzen 9 9950X (Zen 5), Fedora 45 (kernel 7.3), Temurin 25.0.5, one thread, clock not pinned (boost on). GB/s of uncompressed output, JMH mean ± 99.9% error over 5 one-second iterations:

| corpus | snappy-java | native-gcc | native-clang | java-plain | java-vector | java-vector-roomy |
|---|---|---|---|---|---|---|
| midjourney | 1.29 | 2.43 | **2.88** | 2.12 | 2.28 | 2.42 |
| taxi | 1.70 | 2.59 | **4.01** | 2.04 | 2.95 | 2.89 |
| urls | 1.89 | 3.31 | **5.95** | 1.80 | 3.61 | 3.88 |
| html | 4.05 | 7.59 | **9.44** | 5.48 | 5.19 | 5.22 |
| geo | 5.16 | 11.18 | **12.67** | 6.59 | 5.86 | 6.05 |

The native columns are GCC 16.2.1 and clang 23.1.6. The raw JMH output is in [results/ryzen-9950x.json](results/ryzen-9950x.json). Most error bars are below ±0.15 GB/s; the widest are snappy-java on html (±0.87) and native-gcc on geo (±0.71). Between JMH forks, individual cells moved by up to 5%.

- **The bundled snappy-java library is the slowest contender on every corpus.** The same Snappy source built with GCC 16 decodes 1.5–2.2× faster, and with clang 2.2–3.2× faster.
- **`java-plain` is ahead of snappy-java as shipped** on every corpus except urls, but well behind the current compilers.
- **`java-vector` is ahead of GCC 16 on taxi and urls and 6% behind it on midjourney,** but at 0.46–0.79× of clang. On the text-like test files (html, geo), `java-plain` is faster.
- **Decoding into a destination with room for the input (`-roomy`) saves the final copy:** 6–7% on midjourney and urls, little on html and geo. On taxi it saves nothing, because each of its 3,604 pages gets its own destination array here.

## Contenders

| name | what it is |
|---|---|
| `snappy-java` | `Snappy.uncompress(byte[], …)` from snappy-java 1.1.10.12, JNI into the library it bundles for this platform |
| `native-gcc`, `native-clang` | Snappy 1.1.10's own sources, the version snappy-java 1.1.10.x bundles, built by [`native/build.sh`](native/build.sh) with `-O2` and CMake's default configuration. A one-function shim ([`native/hwsnappy.cc`](native/hwsnappy.cc)) is called through FFM with `Linker.Option.critical`, straight on the heap arrays |
| `java-plain` | [`PlainJavaDecompressor`](src/main/java/dev/morling/snappybench/PlainJavaDecompressor.java): one element at a time, fixed 8/16-byte moves for short elements, the next element's position computed by arithmetic, a fully checked general path for the rest. No flags needed |
| `java-vector` | [`VectorJavaDecompressor`](src/main/java/dev/morling/snappybench/VectorJavaDecompressor.java), decoding into an array of exactly the uncompressed size (its output is copied there from an internal buffer) |
| `java-vector-roomy` | the same, decoding into an array with room for the compressed input as well, which saves that copy |

The native contenders are not snappy-java's library rebuilt. They skip its JNI wrapper and use CMake's configuration rather than xerial's checked-in `config.h`; on aarch64 that means NEON on where snappy-java has it off. The decompression code is the same, and on x86-64 the call path makes little difference. Built with GCC 16 and clang 23 and called through its own JNI path on the same machine, snappy-java's real library decoded midjourney at 2.21–2.42 and 2.91–3.01 GB/s, against 2.43 and 2.88 here. To measure a rebuilt snappy-java directly, build its native library with its own Makefile and point the `snappy-java` contender at it with `-Dorg.xerial.snappy.lib.path=<dir> -Dorg.xerial.snappy.lib.name=libsnappyjava.so` (passed to JMH with `-jvmArgsAppend`).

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
native/build.sh                                    # optional: libsnappy-gcc/clang in native/out
./run.sh                                           # about 5 minutes for all 30 combinations
```

- **`run.sh`** runs every decompressor available (the native ones only once built) on every corpus that exists, then prints the table above from `results.json`. Extra arguments go to JMH: `./run.sh -p corpus=taxi,urls`, `./run.sh -p decompressor=java-vector -p vectorWidth=32`, `./run.sh -prof perfnorm`.
- **`native/build.sh`** builds in a Fedora 45 container, and the libraries it produces need only libc, libm and libgcc_s: glibc 2.14 or later on x86-64, 2.17 on aarch64. On a Mac, use `native/build.sh local`, which builds with the host's compilers and CMake (`GXX` and `CLANGXX` select them); the container route produces Linux libraries the macOS JVM can't load.
- **`./mvnw test`** runs the fuzz test: 1,500 random blocks of five kinds, plus 30,000 corrupted or truncated ones, against snappy-java. Before timing anything, the benchmark itself checks every decompressor's output against snappy-java's.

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
