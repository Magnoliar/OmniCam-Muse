#!/bin/bash
# Builds app/src/main/cpp/*.cpp into libjiege_native.so (arm64-v8a) with the host clang and the NDK r29 sysroot,
# without Gradle/CMake. Output: ${OUT:-/workspace/work/out/nat1}/libjiege_native.so (not committed).
# Deps: clang + ld.lld (apt: clang lld llvm), /workspace/work/tools/ndk-sysroot,
#       /workspace/work/tools/ndk-clang-lib (NDK clang runtime: libclang_rt.builtins-aarch64-android.a, libunwind.a).
set -euo pipefail
HERE=$(cd "$(dirname "$0")/../.." && pwd)
SRC=$HERE/app/src/main/cpp
SYSROOT=${SYSROOT:-/workspace/work/tools/ndk-sysroot}
RT=${RT:-/workspace/work/tools/ndk-clang-lib/21/lib/linux}
OUT=${OUT:-/workspace/work/out/nat1}
API=35
TARGET=aarch64-linux-android$API
LIBDIR=$SYSROOT/usr/lib/aarch64-linux-android
command -v clang >/dev/null || sudo -n apt-get install -y clang lld llvm
mkdir -p "$OUT/obj"
CXXFLAGS=(--target=$TARGET --sysroot="$SYSROOT" -std=c++17 -O2 -fPIC -fvisibility=hidden -ffunction-sections
          -fdata-sections -fstack-protector-strong -DANDROID -Wall -Wno-unused-function)
objs=()
pids=()
for f in "$SRC"/*.cpp; do
  o="$OUT/obj/$(basename "${f%.cpp}").o"
  objs+=("$o")
  clang++ "${CXXFLAGS[@]}" -c "$f" -o "$o" &
  pids+=($!)
  # at most 3 compilers at once (shared 7 GB box)
  if [ ${#pids[@]} -ge 3 ]; then wait "${pids[0]}"; pids=("${pids[@]:1}"); fi
done
for p in "${pids[@]}"; do wait "$p"; done
clang++ --target=$TARGET --sysroot="$SYSROOT" -shared -fPIC -fuse-ld=lld -nodefaultlibs \
  -Wl,--no-undefined -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1 -Wl,-soname,libjiege_native.so \
  "${objs[@]}" "$LIBDIR/libc++_static.a" "$LIBDIR/libc++abi.a" "$RT/libclang_rt.builtins-aarch64-android.a" \
  "$RT/aarch64/libunwind.a" -L"$LIBDIR/$API" -llog -ldl -lcamera2ndk -landroid -lEGL -lGLESv3 -lm -lc "$RT/libclang_rt.builtins-aarch64-android.a" \
  -o "$OUT/libjiege_native.so"
llvm-strip --strip-unneeded "$OUT/libjiege_native.so" -o "$OUT/libjiege_native.stripped.so"
echo "built $OUT/libjiege_native.so ($(stat -c %s "$OUT/libjiege_native.so") bytes)"
