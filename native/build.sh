#!/usr/bin/env bash
# Builds the native contenders' libraries into native/out. Linux x86-64 only.
#
# - snappy-java-gcc/, snappy-java-clang/: snappy-java's own JNI library (libsnappyjava.so) from its v1.1.10.12
#   sources with its own Makefile, by the GCC and the clang of a current Fedora.
# - libsnappy-clang.so: the Snappy object files of the clang build above, linked with a one-function shim
#   for FFM instead of snappy-java's JNI code.
#
# All are built against the glibc and the C++ runtime (GCC 10's libstdc++, linked statically, as
# snappy-java does) of the manylinux2014 image, so they run on glibc 2.14 or later, as a manylinux2014
# build of snappy-java does; only the compiler that generates the code is new.
#
#   native/build.sh   build in containers (podman or docker; set CONTAINER_TOOL to choose)
set -euo pipefail
cd "$(dirname "$0")"
[ "$(uname -m)" = x86_64 ] || { echo "x86-64 only" >&2; exit 1; }
TOOL=${CONTAINER_TOOL:-$(command -v podman || command -v docker || true)}
if [ -z "$TOOL" ]; then
  echo "Neither podman nor docker found." >&2
  exit 1
fi
SYSROOT_IMAGE=docker.io/dockcross/manylinux2014-x64:20261117-2eda373
mkdir -p work
if [ ! -f work/sysroot/.done ]; then
  rm -rf work/sysroot && mkdir -p work/sysroot
  cid=$("$TOOL" create "$SYSROOT_IMAGE" true)
  "$TOOL" export "$cid" | tar -x -C work/sysroot usr/include usr/lib64 lib64 opt/rh/devtoolset-10/root/usr/include \
    opt/rh/devtoolset-10/root/usr/lib/gcc
  "$TOOL" rm "$cid" > /dev/null
  touch work/sysroot/.done
fi
"$TOOL" build -t snappy-java-decompress-bench-native -f Dockerfile . > work/image.log 2>&1 \
  || { cat work/image.log >&2; exit 1; }
"$TOOL" run --rm -v "$PWD":/w:Z -w /w snappy-java-decompress-bench-native ./build-inner.sh
