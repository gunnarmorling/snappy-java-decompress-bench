#!/usr/bin/env bash
# Does the work of build.sh, in the container or on the host.
set -euo pipefail
cd "$(dirname "$0")"
V=1.1.10
SHA=49d831bffcc5f3d01482340fe5af59852ca2fe76c3e05df0e67203ebbe0f1d90
mkdir -p work out
sha() { if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }
if [ ! -d work/snappy-$V ]; then
  curl -fsSL -o work/snappy-$V.tar.gz https://github.com/google/snappy/archive/refs/tags/$V.tar.gz
  [ "$(sha work/snappy-$V.tar.gz)" = $SHA ] || { echo "checksum mismatch for snappy-$V.tar.gz" >&2; exit 1; }
  tar xzf work/snappy-$V.tar.gz -C work
fi
S=work/snappy-$V
# CMake's configure step generates config.h and snappy-stubs-public.h; the library itself is built below.
cmake -S $S -B work/config -DSNAPPY_BUILD_TESTS=OFF -DSNAPPY_BUILD_BENCHMARKS=OFF \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 > work/cmake.log 2>&1 || { cat work/cmake.log >&2; exit 1; }
SRC="hwsnappy.cc $S/snappy.cc $S/snappy-sinksource.cc $S/snappy-stubs-internal.cc"
CFLAGS="-O2 -std=c++14 -DNDEBUG -DHAVE_CONFIG_H -fPIC -I$S -Iwork/config -fvisibility=hidden
  -fvisibility-inlines-hidden -fno-exceptions -fno-rtti -nostdlib++"
case "$(uname -s)" in
  Darwin)
    EXT=dylib
    LDFLAGS="-dynamiclib -Wl,-dead_strip -Wl,-exported_symbol,_hw_snappy_decompress" ;;
  *)
    EXT=so
    printf '{ global: hw_snappy_decompress; local: *; };\n' > work/exports.map
    LDFLAGS="-shared -ffunction-sections -fdata-sections -Wl,--gc-sections -Wl,--version-script=work/exports.map" ;;
esac
build() {
  local name=$1 cxx=$2
  if ! command -v "$cxx" >/dev/null; then
    echo "skipping $name: $cxx not found" >&2
    return
  fi
  # shellcheck disable=SC2086
  "$cxx" $CFLAGS $LDFLAGS $SRC -o out/libsnappy-$name.$EXT
  echo "out/libsnappy-$name.$EXT: $("$cxx" --version | head -1)"
}
build gcc "${GXX:-g++}"
build clang "${CLANGXX:-clang++}"
