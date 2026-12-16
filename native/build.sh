#!/usr/bin/env bash
# Builds Snappy 1.1.10 (the version snappy-java 1.1.10.x bundles) twice, with the GCC and the clang of
# a current Fedora, into native/out/libsnappy-gcc.so and native/out/libsnappy-clang.so.
#
#   native/build.sh          build in a container (podman or docker; set CONTAINER_TOOL to choose)
#   native/build.sh local    build with the host's g++/clang++ and cmake (Linux or macOS)
set -euo pipefail
cd "$(dirname "$0")"
if [ "${1:-}" = local ]; then
  exec ./build-inner.sh
fi
TOOL=${CONTAINER_TOOL:-$(command -v podman || command -v docker || true)}
if [ -z "$TOOL" ]; then
  echo "Neither podman nor docker found. Install one, or run: native/build.sh local" >&2
  exit 1
fi
mkdir -p work
"$TOOL" build -t snappy-java-decompress-bench-native -f Dockerfile . > work/image.log 2>&1 \
  || { cat work/image.log >&2; exit 1; }
"$TOOL" run --rm -v "$PWD":/w:Z -w /w snappy-java-decompress-bench-native ./build-inner.sh
