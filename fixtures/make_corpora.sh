#!/usr/bin/env bash
# Turns fixtures/data into the corpora the benchmark reads (corpora/<name>/*.snappy + manifest.txt):
#   midjourney  the 27 Snappy pages of the INT64 column `size` in the three Hugging Face files, as written
#   taxi        every page of the January 2025 taxi file, rewritten as Snappy by PyArrow 26.0.1
#   urls, html, geo   Snappy's test files, each compressed with snappy-java as one block
# Needs python3; the taxi corpus also needs PyArrow (pip install -r fixtures/requirements.txt), the
# test-file corpora the built benchmark jar (./mvnw package).
#   fixtures/make_corpora.sh [midjourney] [taxi] [testdata]     (default: whatever was fetched)
set -euo pipefail
cd "$(dirname "$0")/.."
D=fixtures/data
C=corpora
PY=${PYTHON:-python3}
want=("$@")
if [ ${#want[@]} -eq 0 ]; then
  for w in midjourney taxi testdata; do [ -d $D/$w ] && want+=($w); done
fi
for w in "${want[@]}"; do
  case $w in
    midjourney)
      rm -rf $C/midjourney && mkdir -p $C/midjourney
      $PY -I fixtures/extract_pages.py size $C/midjourney $D/midjourney/000000.parquet $D/midjourney/000017.parquet \
        $D/midjourney/000041.parquet > $C/midjourney/manifest.txt
      ;;
    taxi)
      $PY -I - $D/taxi/yellow_tripdata_2025-01.parquet $D/taxi/yellow_tripdata_2025-01-snappy.parquet <<'PY'
import sys
import pyarrow, pyarrow.parquet as pq
if pyarrow.__version__ != "26.0.1":
    print(f"note: PyArrow {pyarrow.__version__}; the published taxi numbers are for the pages 26.0.1 writes", file=sys.stderr)
pq.write_table(pq.read_table(sys.argv[1]), sys.argv[2], compression="snappy")
PY
      rm -rf $C/taxi && mkdir -p $C/taxi
      $PY -I fixtures/extract_pages.py '*' $C/taxi $D/taxi/yellow_tripdata_2025-01-snappy.parquet > $C/taxi/manifest.txt
      ;;
    testdata)
      [ -f target/benchmarks.jar ] || ./mvnw -q -DskipTests package
      for f in urls.10K:urls html:html geo.protodata:geo; do
        rm -rf $C/${f#*:}
        java --enable-native-access=ALL-UNNAMED -cp target/benchmarks.jar dev.morling.snappybench.MakeTestdataCorpus $D/testdata/${f%%:*} $C/${f#*:}
      done
      ;;
    *) echo "unknown corpus $w" >&2; exit 1 ;;
  esac
done
for d in $C/*/; do
  awk -v n="$(basename "$d")" 'NF >= 5 {p++; c += $4; u += $5} END {printf "%-11s %5d blocks %9.1f MiB compressed %9.1f MiB uncompressed\n", n, p, c / 1048576, u / 1048576}' "$d/manifest.txt"
done
