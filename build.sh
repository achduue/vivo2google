#!/usr/bin/env bash
# Builds vivo2google.apk entirely on an aarch64 Android device.
#
# No Gradle: the only host-specific tool is aapt2, which Google ships for x86_64 only, so
# it is run through qemu-user with an extracted x86_64 glibc. Everything else — javac, d8,
# apksigner, zipalign, keytool — is architecture-independent or installed as arm64.
set -euo pipefail
cd "$(dirname "$0")"

SDK=${ANDROID_SDK:-/root/workspace/sdk37}
ANDROID_JAR="$SDK/platforms/android-37.1/android.jar"
BUILD_TOOLS="$SDK/build-tools/37.0.0"
AAPT2=${AAPT2:-/usr/local/bin/aapt2-qemu}
JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-arm64}
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$BUILD_TOOLS:$PATH"
OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"

echo "== compile resources"
"$AAPT2" compile --dir res -o "$OUT/resources.zip"

echo "== link resources and manifest"
"$AAPT2" link -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  -R "$OUT/resources.zip" \
  --java "$OUT/gen" \
  --min-sdk-version 30 --target-sdk-version 36 \
  --auto-add-overlay

echo "== javac"
find src -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 --release 11 -Xlint:-options \
  -cp "$ANDROID_JAR" -d "$OUT/classes" "@$OUT/sources.txt"

echo "== d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
d8 --min-api 30 --lib "$ANDROID_JAR" --output "$OUT/dex" "@$OUT/classes.txt"

echo "== package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -j "../unsigned.apk" classes.dex)

echo "== align"
zipalign -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "== sign"
KEYSTORE=${KEYSTORE:-$HOME/.vivo2google.keystore}
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -alias vivo2google \
    -storepass vivo2google -keypass vivo2google \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=vivo2google, OU=DSH, O=DSH, C=CN"
fi
apksigner sign --ks "$KEYSTORE" --ks-pass pass:vivo2google \
  --key-pass pass:vivo2google --out "$OUT/vivo2google.apk" "$OUT/aligned.apk"
apksigner verify --print-certs "$OUT/vivo2google.apk" | head -3
/usr/bin/aapt dump badging "$OUT/vivo2google.apk" | head -4
ls -la "$OUT/vivo2google.apk"
