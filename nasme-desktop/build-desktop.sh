#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
WORK_DIR="/tmp/nasme-desktop-build"
STAGE_DIR="$WORK_DIR/fat"
DIST_DIR="$WORK_DIR/dist"

AAR_PATH="$ROOT_DIR/release/imadlibrary-release.aar"
if [[ ! -f "$AAR_PATH" ]]; then
  echo "ERROR: $AAR_PATH not found. Run ./gradlew :imadlibrary:assembleRelease first."
  exit 1
fi

GRADLE_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"
JSCH_JAR="$(find "$GRADLE_HOME/caches" -name "jsch-0.2.25.jar" 2>/dev/null | head -n 1 || true)"
KOTLIN_STDLIB="$(find "$GRADLE_HOME/caches" -name "kotlin-stdlib-2.*.jar" 2>/dev/null | sort -V | tail -n 1 || true)"
COROUTINES_JAR="$(find "$GRADLE_HOME/caches" -name "kotlinx-coroutines-core-jvm-*.jar" 2>/dev/null | sort -V | tail -n 1 || true)"

if [[ -z "$JSCH_JAR" || -z "$KOTLIN_STDLIB" || -z "$COROUTINES_JAR" ]]; then
  echo "ERROR: Missing cached dependency JARs under $GRADLE_HOME/caches"
  echo "  jsch=$JSCH_JAR"
  echo "  kotlin=$KOTLIN_STDLIB"
  echo "  coroutines=$COROUTINES_JAR"
  exit 1
fi

rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR/aar" "$WORK_DIR/classes" "$STAGE_DIR" "$DIST_DIR" "$ROOT_DIR/release"

# 1. Extract imadlibrary AAR
(cd "$WORK_DIR/aar" && jar xf "$AAR_PATH")

# 2. Compile shims + NASME Desktop GUI (Java 17 bytecode so both Java 17 & 21+ work on user PCs)
CP="$WORK_DIR/aar/classes.jar:$JSCH_JAR:$KOTLIN_STDLIB:$COROUTINES_JAR"
javac --release 17 -encoding UTF-8 -cp "$CP" -d "$WORK_DIR/classes" \
  "$SCRIPT_DIR/shims/android/content/res/AssetManager.java" \
  "$SCRIPT_DIR/shims/android/content/Context.java" \
  "$SCRIPT_DIR/shims/android/util/Base64.java" \
  "$SCRIPT_DIR/shims/org/json/JSONObject.java" \
  "$SCRIPT_DIR/src/com/nasme/desktop/SystemProxyHelper.java" \
  "$SCRIPT_DIR/src/com/nasme/desktop/NasmeSpeedTester.java" \
  "$SCRIPT_DIR/src/com/nasme/desktop/NasmeIconGenerator.java" \
  "$SCRIPT_DIR/src/com/nasme/desktop/NasmeComponents.java" \
  "$SCRIPT_DIR/src/com/nasme/desktop/NasmeFrame.java" \
  "$SCRIPT_DIR/src/com/nasme/desktop/NasmeMain.java"

# 3. Generate crisp 256x256 PNG icon
java -Djava.awt.headless=true -cp "$WORK_DIR/classes" \
  com.nasme.desktop.NasmeIconGenerator "$DIST_DIR/nasme-icon.png"

# 4. Build self-contained Fat JAR (merge classes + dependencies + assets)
for J in "$JSCH_JAR" "$KOTLIN_STDLIB" "$COROUTINES_JAR" "$WORK_DIR/aar/classes.jar"; do
  (cd "$STAGE_DIR" && jar xf "$J")
done
# Strip signatures and conflicting module-info
rm -rf "$STAGE_DIR/META-INF/"*.SF "$STAGE_DIR/META-INF/"*.DSA "$STAGE_DIR/META-INF/"*.RSA \
       "$STAGE_DIR/META-INF/MANIFEST.MF" "$STAGE_DIR/module-info.class" \
       "$STAGE_DIR/META-INF/versions"

# Copy compiled desktop + shim classes on top
cp -r "$WORK_DIR/classes/"* "$STAGE_DIR/"
# Embed imad_servers.json and icon
mkdir -p "$STAGE_DIR/assets"
cp "$WORK_DIR/aar/assets/imad_servers.json" "$STAGE_DIR/assets/imad_servers.json"
cp "$DIST_DIR/nasme-icon.png" "$STAGE_DIR/nasme-icon.png"

cat > "$WORK_DIR/MANIFEST.MF" <<'EOF'
Manifest-Version: 1.0
Main-Class: com.nasme.desktop.NasmeMain
Implementation-Title: NASME Desktop
Implementation-Version: 1.0.0
EOF

jar cfm "$DIST_DIR/NASME.jar" "$WORK_DIR/MANIFEST.MF" -C "$STAGE_DIR" .

# 5. Copy launchers & README
cp "$SCRIPT_DIR/NASME-Linux-Mint.sh" "$DIST_DIR/"
cp "$SCRIPT_DIR/Install-Linux-Mint-Shortcut.sh" "$DIST_DIR/"
cp "$SCRIPT_DIR/NASME-Windows.bat" "$DIST_DIR/"
cp "$SCRIPT_DIR/README-NASME.txt" "$DIST_DIR/"
chmod +x "$DIST_DIR/NASME-Linux-Mint.sh" "$DIST_DIR/Install-Linux-Mint-Shortcut.sh"

# 6. Publish to release/
cp "$DIST_DIR/NASME.jar" "$ROOT_DIR/release/NASME.jar"
rm -f "$ROOT_DIR/release/NASME-Desktop.zip"
(cd "$DIST_DIR" && zip -r -9 "$ROOT_DIR/release/NASME-Desktop.zip" .)

ls -lh "$ROOT_DIR/release/NASME.jar" "$ROOT_DIR/release/NASME-Desktop.zip"
echo "BUILD_DESKTOP_OK"
