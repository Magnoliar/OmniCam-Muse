#!/bin/bash
# Linux port of run.ps1: offline tests for the filter catalogs, group injection and preset selection (plain JVM).
# Needs a JDK on PATH, local.properties (sdk.dir) and the Gradle cache of one finished build (DexKit AAR, kotlin-stdlib).
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
PROJECT=$(cd "$HERE/../.." && pwd)
sdk=$(sed -n 's/^sdk.dir=//p' "$PROJECT/local.properties" | tr -d '\r')
android=$(ls -d "$sdk"/platforms/*/ | sort -V -r | while read -r d; do [ -f "$d/android.jar" ] && { echo "$d/android.jar"; break; }; done)
[ -n "$android" ] || { echo "no android.jar under $sdk/platforms" >&2; exit 1; }
xposed="$PROJECT/app/libs/api-82.jar"
out=$(mktemp -d -t jiege_offline_tests.XXXX)
trap 'rm -rf "$out"' EXIT
J="$PROJECT/app/src/main/java/local/jiege"

javac -encoding UTF-8 -d "$out" -cp "$xposed" "$HERE/shim/de/robv/android/xposed/XposedHelpers.java"

sources=("$J"/hook/filters/*.java "$J/hook/common/Log.java" "$J/hook/common/Diagnostics.java"
         "$J/settings/DiagnosticsContract.java" "$J/hook/common/Settings.java" "$J/hook/common/Symbols.java"
         "$J/hook/common/SymbolSearch.java")
cache=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1
dexkit=$(find "$cache/org.luckypray/dexkit" -name 'dexkit-*.aar' ! -name '*sources*' 2>/dev/null | sort -r | head -1)
[ -n "$dexkit" ] || { echo "DexKit AAR not in the Gradle cache (run a Gradle build once)" >&2; exit 1; }
(cd "$out" && unzip -q -o "$dexkit" classes.jar)
kotlin=$(find "$cache/org.jetbrains.kotlin/kotlin-stdlib" -name 'kotlin-stdlib-2*.jar' ! -name '*sources*' 2>/dev/null | head -1)
[ -n "$kotlin" ] || { echo "kotlin-stdlib not in the Gradle cache" >&2; exit 1; }
cp="$xposed:$out/classes.jar:$kotlin"
sources+=("$J"/lut/*.java "$J/settings/MasterFilterContract.java" "$J/settings/MasterFilterStore.java"
          "$J/settings/ModuleSettings.java" "$J/settings/X10Switches.java" "$J/settings/LaunchModes.java" "$J/settings/ModelPresets.java"
          "$HERE/MasterLooksOfflineTest.java" "$J/settings/MasterLooks.java" "$HERE/StoreOfflineTest.java"
          "$HERE/FiltersOfflineTest.java" "$HERE/LutBakerOfflineTest.java")
javac -encoding UTF-8 -d "$out" -cp "$out:$cp:$android" "${sources[@]}"
java -Dfile.encoding=UTF-8 -cp "$out:$cp:$android" FiltersOfflineTest
java -Dfile.encoding=UTF-8 -cp "$out:$cp:$android" LutBakerOfflineTest "$PROJECT"
java -Dfile.encoding=UTF-8 -cp "$out:$cp:$android" StoreOfflineTest "$PROJECT"
java -cp "$out" MasterLooksOfflineTest
echo "offline tests passed"
