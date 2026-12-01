#!/bin/bash
# Linux (incl. aarch64 hosts) equivalent of build.ps1: catalog check, module script syntax check, Gradle
# :app:assembleRelease, signed APK -> module/omnicam-muse-<version>.apk, KSU zip via tools/zip_module.py,
# then the plain-JVM offline tests (tools/offline_tests/run.sh, needs the Gradle cache of a first build).
#
# Usage: tools/build_linux.sh [--prebuilt-native] [--skip-tests] [--out DIR]
#   --prebuilt-native  build libjiege_native.so with tools/x10pm/build_native.sh (host clang + NDK sysroot) and
#                      package it instead of running CMake/NDK inside Gradle (fallback for hosts where the NDK
#                      toolchain cannot run). Does not change the normal build.
#   --out DIR          also copy <DIR>/OmniCam-Muse-x10pm.apk, OmniCam-Muse-x10pm-ksu.zip and SHA256SUMS.
# Environment (defaults for the Hark aarch64 box):
#   ANDROID_HOME   /workspace/work/buildenv/android-sdk   (platforms;android-37.0, build-tools;37.0.0, cmake;3.22.1,
#                  ndk;29.0.14206865; on aarch64 the x86-64 binaries are wrapped by tools/linux/qemu_wrap.sh)
#   JAVA_HOME      /workspace/work/tools/jdk17
#   GRADLE_USER_HOME  /workspace/work/buildenv/gradle-home (if /workspace/work/buildenv exists)
#   AAPT2          aapt2 for AGP (Maven com.android.tools.build:aapt2:<AGP>-linux, qemu-wrapped on aarch64);
#                  default /workspace/work/buildenv/aapt2/aapt2 when present
#   GRADLE_HEAP    Gradle JVM heap (default 1536m) or GRADLE_JVMARGS (whole org.gradle.jvmargs); GRADLE_WORKERS (default 1)
#   OMNICAM_KEYSTORE / OMNICAM_KEY_ALIAS / OMNICAM_STORE_PASSWORD / OMNICAM_KEY_PASSWORD  (as build.ps1); if unset
#                  and /workspace/work/keys/omnicam-x10pm.jks exists, that keystore is used (password from line 4 of
#                  /workspace/work/keys/README.txt, alias omnicam).
#   HTTPS_PROXY with credentials: a local relay (tools/linux/proxy_relay.py) is started for the Java tools.
set -euo pipefail
PROJECT=$(cd "$(dirname "$0")/.." && pwd)
cd "$PROJECT"
PREBUILT=0; TESTS=1; OUT=""
while [ $# -gt 0 ]; do
  case "$1" in
    --prebuilt-native) PREBUILT=1;;
    --skip-tests) TESTS=0;;
    --out) OUT="$2"; shift;;
    *) echo "unknown option $1" >&2; exit 2;;
  esac; shift
done
export ANDROID_HOME=${ANDROID_HOME:-/workspace/work/buildenv/android-sdk}
export JAVA_HOME=${JAVA_HOME:-/workspace/work/tools/jdk17}
# Keep the Gradle cache on the persistent disk (on the Hark box ~ lives on the RAM-backed overlay and is not kept).
[ -z "${GRADLE_USER_HOME:-}" ] && [ -d /workspace/work/buildenv ] && export GRADLE_USER_HOME=/workspace/work/buildenv/gradle-home
export PATH="$JAVA_HOME/bin:$PATH"
PYTHON=${OMNICAM_PYTHON:-python3}
version=$(sed -n 's/^version=\(Muse \)\{0,1\}//p' module/module.prop | tr -d '\r' | head -1)
[ -f local.properties ] || echo "sdk.dir=$ANDROID_HOME" > local.properties

if [ -z "${OMNICAM_KEYSTORE:-}" ] && [ -f /workspace/work/keys/omnicam-x10pm.jks ] && [ ! -f port.keystore ]; then
  export OMNICAM_KEYSTORE=/workspace/work/keys/omnicam-x10pm.jks OMNICAM_KEY_ALIAS=omnicam
  OMNICAM_STORE_PASSWORD=$(sed -n 4p /workspace/work/keys/README.txt); export OMNICAM_STORE_PASSWORD
  export OMNICAM_KEY_PASSWORD=$OMNICAM_STORE_PASSWORD
fi

"$PYTHON" tools/mastercolor/check_catalog.py
bash -n module/post-fs-data.sh module/post-mount.sh module/service.sh
for f in module/customize.sh module/device.sh module/action.sh module/uninstall.sh module/x10pm/x10pm_lib.sh module/x10pm/x10pm_apply.sh; do [ -f "$f" ] && bash -n "$f"; done
# X10PM switches: variants, binds and the restore to stock on a fake /odm (tools/x10pm/test_switches.sh).
bash tools/x10pm/test_switches.sh

# Proxy relay for the JVM (it cannot authenticate CONNECT with Basic credentials from HTTPS_PROXY by itself).
JPROXY=()
RELAY_PID=""
if [ -n "${HTTPS_PROXY:-${https_proxy:-}}" ]; then
  pf=$(mktemp); python3 tools/linux/proxy_relay.py "$pf" & RELAY_PID=$!
  for _ in $(seq 50); do [ -s "$pf" ] && break; sleep 0.1; done
  port=$(cat "$pf"); rm -f "$pf"
  JPROXY=(-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort="$port" -Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort="$port"
          "-Dhttp.nonProxyHosts=localhost|127.0.0.1")
fi
cleanup() { [ -n "$RELAY_PID" ] && kill "$RELAY_PID" 2>/dev/null || true; }
trap cleanup EXIT

# Memory (shared 7 GB box; a 2 GB-heap daemon was OOM-killed in R8): --no-daemon still forks one single-use build
# JVM (Gradle adds its own --add-opens args, so the client never matches); the client stays ~110 MB RSS. 1.5 GB heap
# with SerialGC and capped metaspace/code cache keeps the build JVM near 1.5 GB RSS; the Kotlin compiler runs
# in-process (no Kotlin daemon), one Gradle worker.
JVMARGS=${GRADLE_JVMARGS:-"-Xmx${GRADLE_HEAP:-1536m} -XX:+UseSerialGC -XX:MaxMetaspaceSize=512m -XX:ReservedCodeCacheSize=128m -Dfile.encoding=UTF-8"}
read -r -a JVMARGS_A <<< "$JVMARGS"
GPROPS=(--no-daemon --console=plain "-Dorg.gradle.jvmargs=$JVMARGS"
        "-Dorg.gradle.workers.max=${GRADLE_WORKERS:-1}" -Pkotlin.compiler.execution.strategy=in-process)
AAPT2=${AAPT2:-/workspace/work/buildenv/aapt2/aapt2}
[ -x "$AAPT2" ] && GPROPS+=("-Pandroid.aapt2FromMavenOverride=$AAPT2")
if [ $PREBUILT = 1 ]; then
  NDIR="$PROJECT/build/prebuilt-native"
  rm -rf "$NDIR"; mkdir -p "$NDIR/arm64-v8a"
  OUT="$NDIR/obj" tools/x10pm/build_native.sh
  # Gradle strips debug symbols itself only for CMake outputs; ship the stripped library like CMake's release build.
  cp "$NDIR/obj/libjiege_native.stripped.so" "$NDIR/arm64-v8a/libjiege_native.so"
  GPROPS+=("-Pomnicam.prebuiltNativeDir=$NDIR")
fi

# gradlew has CRLF line endings: run the wrapper jar directly.
java "${JVMARGS_A[@]}" "${JPROXY[@]}" -cp gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain \
  "${JPROXY[@]}" "${GPROPS[@]}" :app:assembleRelease

signed=0
if [ -n "${OMNICAM_KEYSTORE:-}" ]; then [ -f "$OMNICAM_KEYSTORE" ] && signed=1; elif [ -f port.keystore ]; then signed=1; fi
if [ $signed = 1 ]; then apk=app/build/outputs/apk/release/app-release.apk; else apk=app/build/outputs/apk/release/app-release-unsigned.apk; fi
[ -f "$apk" ] || { echo "Missing output: $apk" >&2; exit 1; }
if [ $signed = 0 ]; then echo "Unsigned APK: $apk. Configure OMNICAM_KEYSTORE to produce a signed module."; exit 0; fi

rm -f module/omnicam-muse-*.apk
cp "$apk" "module/omnicam-muse-$version.apk"
zip="OmniCam-Muse-$version-KSU.zip"
"$PYTHON" tools/zip_module.py module "$zip"

if [ $TESTS = 1 ]; then bash tools/offline_tests/run.sh; fi

if [ -n "$OUT" ]; then
  mkdir -p "$OUT"
  cp "$apk" "$OUT/OmniCam-Muse-x10pm.apk"
  cp "$zip" "$OUT/OmniCam-Muse-x10pm-ksu.zip"
  (cd "$OUT" && sha256sum OmniCam-Muse-x10pm.apk OmniCam-Muse-x10pm-ksu.zip > SHA256SUMS)
fi
echo "OK: $apk, $zip"
