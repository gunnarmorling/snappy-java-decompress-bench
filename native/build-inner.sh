#!/usr/bin/env bash
# Does the work of build.sh, in the container. Same sources, Makefile, flags and checked-in
# config.h as snappy-java's own Linux x86-64 build; the compiler is the container's GCC or clang, and
# headers and libraries come from the manylinux2014 sysroot in work/sysroot.
set -euo pipefail
cd "$(dirname "$0")"
V=v1.1.10.12
S=$PWD/work/sysroot
GCC10=$S/opt/rh/devtoolset-10/root/usr
GCC10_LIB=$GCC10/lib/gcc/x86_64-redhat-linux/10
GCC10_INC=$GCC10/include/c++/10
mkdir -p work out
[ -d work/snappy-java ] || git -c advice.detachedHead=false clone -q --depth 1 -b $V https://github.com/xerial/snappy-java work/snappy-java
check() {
  local lib=$1 floor
  floor=$(objdump -T $lib | grep -o 'GLIBC_[0-9.]*' | sort -uV | tail -1)
  [ "$(printf '%s\n' GLIBC_2.14 "$floor" | sort -V | tail -1)" = GLIBC_2.14 ] \
    || { echo "$lib needs $floor, more than GLIBC_2.14" >&2; exit 1; }
  if objdump -T $lib | grep -q GLIBCXX; then echo "$lib depends on a shared libstdc++" >&2; exit 1; fi
  echo "$lib: needs $floor"
}
build() {
  local name=$1 cxx=$2
  # The JNI headers are checked in; -o keeps make from regenerating them with javac, which needs a JDK.
  (cd work/snappy-java && make -o src/main/java/org/xerial/snappy/SnappyNative.h \
      -o src/main/java/org/xerial/snappy/BitShuffleNative.h \
      clean-native native-nocmake OS_NAME=Linux OS_ARCH=x86_64 "Linux-x86_64_CXX=$cxx") \
    > work/snappy-java-$name.log 2>&1 || { tail -40 work/snappy-java-$name.log >&2; exit 1; }
  mkdir -p out/snappy-java-$name
  cp work/snappy-java/target/snappy-1.1.10-Linux-x86_64/libsnappyjava.so out/snappy-java-$name/
  echo "out/snappy-java-$name: $(${cxx%% *} --version | head -1)"
  check out/snappy-java-$name/libsnappyjava.so
  readelf -p .comment out/snappy-java-$name/libsnappyjava.so | grep -o "GCC: .*\|clang version [0-9.]*" | sort -u | sed "s/^/  /"
}
# clang takes GCC 10's headers, libstdc++ and libgcc from the sysroot through --gcc-toolchain.
CLANG="clang++ --sysroot=$S --gcc-toolchain=$GCC10"
build clang "$CLANG"
# native-clang: the clang build's Snappy objects with the FFM shim instead of the JNI code, compiled, linked
# and stripped by the same commands as snappy-java's Makefile.
T=work/snappy-java/target
O=$T/snappy-1.1.10-Linux-x86_64
$CLANG -Iwork/snappy-java/lib/inc_linux -O2 -fPIC -fvisibility=hidden -m64 -std=c++11 -DHAVE_CONFIG_H -DNDEBUG \
  -I$T/snappy-1.1.10 -I$O -c hwsnappy.cc -o work/hwsnappy.o
$CLANG -O2 -fPIC -fvisibility=hidden -m64 -std=c++11 -o out/libsnappy-clang.so work/hwsnappy.o \
  $O/snappy-sinksource.o $O/snappy-stubs-internal.o $O/snappy-c.o $O/snappy.o -shared -static-libgcc -static-libstdc++
strip out/libsnappy-clang.so
check out/libsnappy-clang.so
# GCC compiles against GCC 10's C++ headers. clang's driver does the final link: GCC's driver adds its own
# library directories, which would pull in the container's glibc. Linking generates no code, so everything
# in the library is GCC's output or GCC 10's runtime.
cat > work/gcc-cxx <<EOF
#!/bin/sh
case " \$* " in
  *" -shared "*) exec clang++ --sysroot=$S --gcc-toolchain=$GCC10 "\$@" ;;
  *) exec g++ --sysroot=$S -nostdinc++ -isystem $GCC10_INC -isystem $GCC10_INC/x86_64-redhat-linux \\
       -isystem $GCC10_INC/backward "\$@" ;;
esac
EOF
chmod +x work/gcc-cxx
build gcc "$PWD/work/gcc-cxx"
