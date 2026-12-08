#!/usr/bin/env bash
# 无 Gradle 构建：aapt2 -> javac -> d8 -> jar -> zipalign -> apksigner
# 工具链路径可用环境变量覆盖，方便在 CI（Linux）里跑。
set -e

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

JDK="${JDK_HOME:-G:/ANZUO/toolchain/jdk/jdk-17.0.20.1+1}"
BT="${BUILD_TOOLS:-G:/ANZUO/toolchain/sdk/build-tools/34.0.0}"
PLATFORM="${ANDROID_JAR:-G:/ANZUO/toolchain/sdk/platforms/android-34/android.jar}"

# Windows 的工具带 .exe 后缀，Linux/macOS 没有
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) EXE=".exe" ;;
  *) EXE="" ;;
esac

rm -rf build
mkdir -p build/classes build/dex

echo "[1/7] aapt2 compile (res)"
"$BT/aapt2$EXE" compile --dir res -o build/res.zip

echo "[2/7] aapt2 link (manifest + res -> apk)"
"$BT/aapt2$EXE" link -o build/base.apk -I "$PLATFORM" \
  --manifest AndroidManifest.xml \
  -R build/res.zip --auto-add-overlay \
  --java build/gen \
  --min-sdk-version 30 --target-sdk-version 34

echo "[3/7] javac"
"$JDK/bin/javac$EXE" --release 11 -encoding UTF-8 -cp "$PLATFORM" -d build/classes \
  $(find src build/gen -name "*.java")

echo "[4/7] d8 (class -> dex)"
"$JDK/bin/java$EXE" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --min-api 30 --lib "$PLATFORM" --output build/dex \
  $(find build/classes -name "*.class")

echo "[5/7] jar (dex -> apk)"
"$JDK/bin/jar$EXE" uf build/base.apk -C build/dex classes.dex

echo "[6/7] zipalign"
"$BT/zipalign$EXE" -f -p 4 build/base.apk build/aligned.apk

echo "[7/7] sign"
if [ ! -f debug.keystore ]; then
  "$JDK/bin/keytool$EXE" -genkeypair -keystore debug.keystore \
    -storepass android -keypass android -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$JDK/bin/java$EXE" -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool sign \
  --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
  --out build/btbattery.apk build/aligned.apk
"$JDK/bin/java$EXE" -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool verify build/btbattery.apk

echo "=== 产物 ==="
ls -lh build/btbattery.apk
