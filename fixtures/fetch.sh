#!/usr/bin/env bash
# Downloads the source data into fixtures/data (about 530 MB; nothing is redistributed by this repo).
#   fixtures/fetch.sh [midjourney] [taxi] [testdata]     (default: all three)
set -euo pipefail
cd "$(dirname "$0")"
sha() { if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }
get() {
  local url=$1 out=$2 want=$3
  mkdir -p "$(dirname "$out")"
  if [ -f "$out" ] && [ "$(sha "$out")" = "$want" ]; then
    return
  fi
  echo "fetching $url"
  curl -fsSL --retry 3 -o "$out.part" "$url"
  mv "$out.part" "$out"
  [ "$(sha "$out")" = "$want" ] || echo "WARNING: $out differs from the file the published numbers were measured on" >&2
}
want=("$@")
[ ${#want[@]} -gt 0 ] || want=(midjourney taxi testdata)
for w in "${want[@]}"; do
  case $w in
    midjourney)
      # Three files of the Hugging Face dataset vivym/midjourney-messages (about 150 MB each).
      HF=https://huggingface.co/datasets/vivym/midjourney-messages/resolve/main/data
      get $HF/000000.parquet data/midjourney/000000.parquet 3300e29fcac740647be4b07d9c638cb42496183293cb52b12ae91bf4bc875fd8
      get $HF/000017.parquet data/midjourney/000017.parquet 8f215df7ed5913d4e159f3ffaefe31c6c83878ef9822a0269217458f1e00dc5c
      get $HF/000041.parquet data/midjourney/000041.parquet 3b2d71c421358b0f380bf7097693596a2e3d3b3081f5930003365b7af9cb54f1
      ;;
    taxi)
      # NYC TLC yellow taxi trips, January 2025.
      get https://d37ci6vzurychx.cloudfront.net/trip-data/yellow_tripdata_2025-01.parquet \
        data/taxi/yellow_tripdata_2025-01.parquet 9af277e4c0d3f9deb30644da822981e1e7df6af58313170fd3aa8a474485488a
      ;;
    testdata)
      # Snappy's own benchmark files.
      T=https://raw.githubusercontent.com/google/snappy/1.1.10/testdata
      get $T/urls.10K data/testdata/urls.10K 0319ce7fe1f51b14eace3de879fe7da15418d1525d3176c2b26c5985943a3cad
      get $T/html data/testdata/html 5912445a6d50df1079f022d7e01fa615f5d128d53bad88acbf4f49e62a7ea759
      get $T/geo.protodata data/testdata/geo.protodata 7c2875cd6d06c954240ba644618d1e1f2a167e4541731f019de5b4c1f8080f24
      ;;
    *) echo "unknown fixture $w" >&2; exit 1 ;;
  esac
done
