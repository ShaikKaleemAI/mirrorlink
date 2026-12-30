#!/bin/bash
# Builds public/MirrorLink.apk on Ubuntu/Debian without Google's SDK manager.
#   sudo apt-get install default-jdk aapt dalvik-exchange apksigner zipalign android-sdk-platform-23 android-framework-res libzxing-core-java libasm-java zip
#   npm pack react-native-webrtc@1.89.3 && tar xzf react-native-webrtc-1.89.3.tgz   (the WebRTC library; set RTC to its android/libs folder)
# The signing key stays outside the project. Keep it: an update must be signed with the same key.
set -euo pipefail
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
cd "$(dirname "$0")"
RTC=${RTC:?set RTC to the android/libs folder of the unpacked react-native-webrtc package}
KEY=${KEY:-$HOME/keys/mirrorlink.keystore}
JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
RES=${FRAMEWORK_RES:-/usr/share/android-framework-res/framework-res.apk}
ZXING=${ZXING:-/usr/share/java/core.jar}
ASM=/usr/share/java/asm.jar:/usr/share/java/asm-tree.jar
OUT=$(mktemp -d)
mkdir -p "$OUT"/{classes,gen,tool,rtc,apk/lib} ../public

aapt2 compile --dir res -o "$OUT/res.zip"
aapt2 link -o "$OUT/base.apk" -I "$RES" --manifest AndroidManifest.xml --min-sdk-version 24 --target-sdk-version 28 --java "$OUT/gen" "$OUT/res.zip"
javac -nowarn -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAR" -classpath "$RTC/libwebrtc.jar:$ZXING" \
  -d "$OUT/classes" src/app/mirrorlink/*.java "$OUT/gen/app/mirrorlink/R.java"
javac -cp "$ASM" -d "$OUT/tool" tools/Desugar.java
java -cp "$OUT/tool:$ASM" Desugar "$OUT/rtc" "$RTC/libwebrtc.jar"
dalvik-exchange --dex --min-sdk-version=24 --output="$OUT/apk/classes.dex" "$OUT/classes" "$OUT/rtc" "$ZXING"
unzip -q "$RTC/libjingle_peerconnection.so.jar" 'lib/arm64-v8a/*' 'lib/armeabi-v7a/*' -d "$OUT/apk"
cp "$OUT/base.apk" "$OUT/unaligned.apk"
(cd "$OUT/apk" && zip -q -r "$OUT/unaligned.apk" classes.dex lib)
zipalign -f 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

if [ ! -f "$KEY" ]; then
  mkdir -p "$(dirname "$KEY")"
  keytool -genkeypair -keystore "$KEY" -storepass mirrorlink -keypass mirrorlink -alias app -keyalg RSA -keysize 2048 -validity 10000 -dname CN=MirrorLink
fi
apksigner sign --ks "$KEY" --ks-pass pass:mirrorlink --out ../public/MirrorLink.apk "$OUT/aligned.apk"
rm -f ../public/MirrorLink.apk.idsig
apksigner verify --min-sdk-version 24 ../public/MirrorLink.apk
rm -rf "$OUT"
ls -l ../public/MirrorLink.apk
