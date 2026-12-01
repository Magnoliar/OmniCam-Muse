#!/bin/bash
# javac_check.sh <git-ref|WORKTREE> <out.txt>: type-check all Java sources (no Kotlin) of a ref; writes javac diagnostics.
# Deps: /workspace/work/tools/jdk17, platform37/android-37.0/android.jar (platform-37.0_r02.zip; ANDROID_JAR overrides), mvn/dexkit-2.3.0.jar, mvn/kotlin-stdlib-2.1.0.jar, app/libs/*.jar.
set -e
T=/workspace/work/tools
ref=$1; out=$2; here=$(cd "$(dirname "$0")/../.." && pwd)
src=$(mktemp -d)
if [ "$ref" = WORKTREE ]; then cp -r "$here/app/src/main/java" "$src/"; cp -r "$here/app/libs" "$src/libs";
else git -C "$here" archive "$ref" app/src/main/java app/libs | tar -x -C "$src" && mv "$src/app/src/main/java" "$src/java" && mv "$src/app/libs" "$src/libs"; fi
AJ=${ANDROID_JAR:-$T/platform37/android-37.0/android.jar}
cp=$AJ:$T/mvn/dexkit-2.3.0.jar:$T/mvn/kotlin-stdlib-2.1.0.jar:$(ls "$src"/libs/*.jar | tr '\n' ':')
find "$src/java" -name '*.java' > "$src/files"
"$T/jdk17/bin/javac" -J-Xmx700m -encoding UTF-8 -source 17 -target 17 -proc:none -Xmaxerrs 10000 -nowarn \
  -cp "$cp" -d "$src/out" @"$src/files" > "$out.raw" 2>&1 || true
sed "s#$src/java/##" "$out.raw" > "$out"; rm -f "$out.raw"
grep -c "error:" "$out" || true
rm -rf "$src"
