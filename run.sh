#!/usr/bin/env bash
# Builds the benchmark if needed and runs every available decompressor on every corpus, single-threaded.
# Extra arguments go to JMH, e.g.  ./run.sh -p corpus=taxi,urls   or   ./run.sh -p vectorWidth=32
set -euo pipefail
cd "$(dirname "$0")"
[ -f target/benchmarks.jar ] || ./mvnw -q -DskipTests package
[ -d corpora ] || { echo "No corpora yet: run fixtures/fetch.sh and fixtures/make_corpora.sh first." >&2; exit 1; }
corpora=$(cd corpora && ls -d */ | tr -d / | paste -sd, -)
decs=snappy-java
for n in gcc clang; do
  if [ -f native/out/snappy-java-$n/libsnappyjava.so ]; then decs=$decs,snappy-java-$n; fi
done
if ls native/out/libsnappy-clang.* >/dev/null 2>&1; then decs=$decs,native-clang; fi
decs=$decs,aircompressor,java-plain,java-vector,java-vector-roomy
defaults=()
[[ " $* " == *" corpus="* ]] || defaults+=(-p corpus="$corpora")
[[ " $* " == *" decompressor="* ]] || defaults+=(-p decompressor="$decs")
java -jar target/benchmarks.jar DecompressBenchmark "${defaults[@]}" -rf json -rff results.json "$@"
python3 -I scripts/table.py results.json corpora
