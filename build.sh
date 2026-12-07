#!/usr/bin/env bash
set -e
cd /e/tools/btbattery

JDK="G:/ANZUO/toolchain/jdk/jdk-17.0.20.1+1"
BT="G:/ANZUO/toolchain/sdk/build-tools/34.0.0"
PLATFORM="G:/ANZUO/toolchain/sdk/platforms/android-34/android.jar"

rm -rf build
mkdir -p build/classes build/dex

echo "[1/7] aapt2 compile (res)"
"$BT/aapt2.exe" compile --dir res -o build/res.zip

echo "[2/7] aapt2 link (manifest + res -> apk)"
"$BT/aapt2.exe" link -o build/base.apk -I "$PLATFORM" \
  --manifest AndroidManifest.xml \
  -R build/res.zip --auto-add-overlay \
  --java build/gen \
  --min-sdk-version 30 --target-sdk-version 34

echo "[3/7] javac"
"$JDK/bin/javac.exe" --release 11 -encoding UTF-8 -cp "$PLATFORM" -d build/classes \
  $(find src build/gen -name "*.java")

echo "[4/7] d8 (class -> dex)"
"$JDK/bin/java.exe" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --min-api 30 --lib "$PLATFORM" --output build/dex \
  $(find build/classes -name "*.class")

echo "[5/7] jar (dex -> apk)"
"$JDK/bin/jar.exe" uf build/base.apk -C build/dex classes.dex

echo "[6/7] zipalign"
"$BT/zipalign.exe" -f -p 4 build/base.apk build/aligned.apk

echo "[7/7] sign"
if [ ! -f debug.keystore ]; then
  "$JDK/bin/keytool.exe" -genkeypair -keystore debug.keystore \
    -storepass android -keypass android -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$JDK/bin/java.exe" -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool sign \
  --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
  --out build/btbattery.apk build/aligned.apk
"$JDK/bin/java.exe" -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool verify build/btbattery.apk

echo "=== 产物 ==="
ls -lh build/btbattery.apk
