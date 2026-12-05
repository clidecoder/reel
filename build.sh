#!/bin/bash
# Build and sign the Reel APK with plain SDK tools (no Gradle).
set -euo pipefail
cd "$(dirname "$0")"
BT=~/Android/Sdk/build-tools/36.0.0
JAR=~/Android/Sdk/platforms/android-35/android.jar
rm -rf build && mkdir -p build/gen build/classes build/dex
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/unsigned.apk -I $JAR --manifest AndroidManifest.xml \
    --java build/gen build/res.zip
javac -source 17 -target 17 -classpath $JAR -d build/classes \
    $(find src build/gen -name '*.java') 2>&1 | grep -v "warning: \[options\]" || true
$BT/d8 --min-api 29 --lib $JAR --output build/dex $(find build/classes -name '*.class')
cp build/dex/classes.dex build/ && (cd build && zip -qj unsigned.apk classes.dex)
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
$BT/apksigner sign --ks ~/.android/debug.keystore --ks-pass pass:android \
    --out deluxified-reel.apk build/aligned.apk
echo "built $(pwd)/deluxified-reel.apk"
