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
# Android 14 compile files: https://github.com/Sable/android-platforms (android-34/android.jar)
JAR=${ANDROID_JAR:?set ANDROID_JAR to an android.jar for API 34}
SITE=${SITE:-https://mirrorlink-pr0z.onrender.com}   # where the app looks for updates when the download was not stamped
RES=${FRAMEWORK_RES:-/usr/share/android-framework-res/framework-res.apk}
ZXING=${ZXING:-/usr/share/java/core.jar}
ASM=/usr/share/java/asm.jar:/usr/share/java/asm-tree.jar
OUT=$(mktemp -d)
mkdir -p "$OUT"/{classes,gen,tool,rtc,apk/lib} ../public

cp -r res "$OUT/res"
BUILT=$(TZ=Asia/Kolkata date '+%-d %b %Y, %H:%M IST')
printf '<?xml version="1.0" encoding="utf-8"?>\n<resources><string name="site">%s</string><string name="built">%s</string></resources>\n' "$SITE" "$BUILT" > "$OUT/res/values/site.xml"
aapt2 compile --dir "$OUT/res" -o "$OUT/res.zip"
# the viewer page, so that "Nearby" works with no internet
mkdir -p "$OUT/assets" && cp ../public/view.html ../public/files.html ../public/style.css ../public/secure.js "$OUT/assets/"
cp "$(cd .. && node -p "require.resolve('qrcode-generator')")" "$OUT/assets/qr.js"
cp "$(cd .. && node -p "require.resolve('jsqr')")" "$OUT/assets/jsqr.js"
link() { aapt2 link -o "$1" -A "$OUT/assets" -I "$RES" --manifest "$2" --min-sdk-version 24 --target-sdk-version 34 "${@:3}" "$OUT/res.zip"; }
link "$OUT/control.apk" AndroidManifest.xml --java "$OUT/gen"
# the standard edition leaves out the accessibility service, so Play Protect lets it install from a download
sed '/control:start/,/control:end/d' AndroidManifest.xml > "$OUT/AndroidManifest.xml"
link "$OUT/standard.apk" "$OUT/AndroidManifest.xml"
javac -nowarn -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAR" -classpath "$RTC/libwebrtc.jar:$ZXING" \
  -d "$OUT/classes" src/app/mirrorlink/*.java "$OUT/gen/app/mirrorlink/R.java"
javac -cp "$ASM" -d "$OUT/tool" tools/Desugar.java
java -cp "$OUT/tool:$ASM" Desugar "$OUT/rtc" "$RTC/libwebrtc.jar"
# open the app's screen on this computer first: a build that would close on opening is not produced
javac -cp "$ASM" -d "$OUT/tool" tools/LaunchTest.java
java -cp "$OUT/tool:$ASM" LaunchTest "$JAR" "$OUT/classes"
dalvik-exchange --dex --min-sdk-version=24 --output="$OUT/apk/classes.dex" "$OUT/classes" "$OUT/rtc" "$ZXING"
unzip -q "$RTC/libjingle_peerconnection.so.jar" 'lib/arm64-v8a/*' 'lib/armeabi-v7a/*' -d "$OUT/apk"
if [ ! -f "$KEY" ]; then
  mkdir -p "$(dirname "$KEY")"
  keytool -genkeypair -keystore "$KEY" -storepass mirrorlink -keypass mirrorlink -alias app -keyalg RSA -keysize 2048 -validity 10000 -dname CN=MirrorLink
fi
pack() { # $1 = linked edition, $2 = output name
  cp "$OUT/$1.apk" "$OUT/unaligned.apk"
  (cd "$OUT/apk" && zip -q -r "$OUT/unaligned.apk" classes.dex lib)
  zipalign -f 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"
  apksigner sign --ks "$KEY" --ks-pass pass:mirrorlink --out "../public/$2" "$OUT/aligned.apk"
  rm -f "../public/$2.idsig" "$OUT/aligned.apk" "$OUT/unaligned.apk"
  apksigner verify --min-sdk-version 24 "../public/$2"
}
pack standard MirrorLink.apk
pack control MirrorLink-control.apk
rm -rf "$OUT"
# tell installed apps that this is now the only version that runs
python3 ../tools/version.py android "code=$(grep -o 'versionCode="[0-9]*"' AndroidManifest.xml | grep -o '[0-9]*')" "name=$(grep -o 'versionName="[^"]*"' AndroidManifest.xml | cut -d'"' -f2)" "date=$BUILT"
ls -l ../public/*.apk
