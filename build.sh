#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export LANG=C.UTF-8 LC_ALL=C.UTF-8
TOOLS="$HOME/workspace/kaiadan_apk/tools"
export JAVA_HOME="$TOOLS/jdk"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$TOOLS/android-sdk/build-tools/34.0.0"
ANDROID_JAR="$TOOLS/android-sdk/platforms/android-34/android.jar"
APP="$PWD/app"; BUILD="$PWD/build"
OUT="$PWD/output/APK_AI工坊_v1.5.apk"
rm -rf "$BUILD"; mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$PWD/output"
"$BT/aapt2" compile --dir "$APP/res" -o "$BUILD/res.zip"
"$BT/aapt2" link -o "$BUILD/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$APP/AndroidManifest.xml" -A "$APP/assets" \
  --java "$BUILD/gen" --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 22 --version-name 1.5 "$BUILD/res.zip"
find "$APP/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac -encoding UTF-8 --release 8 -cp "$ANDROID_JAR:$PWD/libs/apksigner.jar" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$BUILD/dex" @"$BUILD/classes.txt" "$PWD/libs/apksigner.jar"
cd "$BUILD/dex" && zip -q "$BUILD/unsigned.apk" classes.dex && cd "$OLDPWD"
if [ ! -f "$PWD/release.keystore" ]; then
  keytool -genkeypair -keystore "$PWD/release.keystore" -alias apkstudio \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -storepass android -keypass android \
    -dname "CN=LvManCang, O=GreenRiceShop, C=CN"
fi
"$BT/zipalign" -p -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
"$BT/apksigner" sign --ks "$PWD/release.keystore" \
  --ks-pass pass:android --key-pass pass:android \
  --out "$OUT" "$BUILD/aligned.apk"
"$BT/apksigner" verify "$OUT" && echo VERIFY_OK
ls -lh "$OUT"
echo "BUILD_OK $OUT"
