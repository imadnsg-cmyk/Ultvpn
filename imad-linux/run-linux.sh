#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
WORK_DIR="/tmp/imad-linux-build"

AAR_PATH="$ROOT_DIR/release/imadlibrary-release.aar"
if [[ ! -f "$AAR_PATH" ]]; then
  AAR_PATH="$ROOT_DIR/imadlibrary/build/outputs/aar/imadlibrary-debug.aar"
fi
if [[ ! -f "$AAR_PATH" ]]; then
  echo "ERROR: Could not find imadlibrary AAR. Build it with ./gradlew :imadlibrary:assembleRelease"
  exit 1
fi

GRADLE_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"
JSCH_JAR="$(find "$GRADLE_HOME/caches" -name "jsch-0.2.25.jar" 2>/dev/null | head -n 1 || true)"
KOTLIN_STDLIB="$(find "$GRADLE_HOME/caches" -name "kotlin-stdlib-2.*.jar" 2>/dev/null | sort -V | tail -n 1 || true)"
COROUTINES_JAR="$(find "$GRADLE_HOME/caches" -name "kotlinx-coroutines-core-jvm-*.jar" 2>/dev/null | sort -V | tail -n 1 || true)"

if [[ -z "$JSCH_JAR" || -z "$KOTLIN_STDLIB" || -z "$COROUTINES_JAR" ]]; then
  echo "ERROR: Required cached jars not found under $GRADLE_HOME/caches"
  echo "  jsch=$JSCH_JAR"
  echo "  kotlin=$KOTLIN_STDLIB"
  echo "  coroutines=$COROUTINES_JAR"
  exit 1
fi

rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR/aar" "$WORK_DIR/classes"
(cd "$WORK_DIR/aar" && jar xf "$AAR_PATH")

CP="$WORK_DIR/classes:$WORK_DIR/aar/classes.jar:$JSCH_JAR:$KOTLIN_STDLIB:$COROUTINES_JAR"

javac -cp "$CP" -d "$WORK_DIR/classes" \
  "$SCRIPT_DIR/shims/android/content/res/AssetManager.java" \
  "$SCRIPT_DIR/shims/android/content/Context.java" \
  "$SCRIPT_DIR/shims/android/util/Base64.java" \
  "$SCRIPT_DIR/shims/org/json/JSONObject.java" \
  "$SCRIPT_DIR/ImadLinuxCli.java"

exec java -cp "$CP" ImadLinuxCli --assets "$WORK_DIR/aar/assets" "$@"
