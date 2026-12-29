#!/bin/sh
# Builds NightVision.apk with Ubuntu's Android tools.
set -e
cd "$(dirname "$0")"
JAR=/usr/lib/android-sdk/platforms/android-23/android.jar
rm -rf out && mkdir -p out/classes out/gen
[ -f release.keystore ] || keytool -genkeypair -keystore release.keystore -storepass nightvision \
  -keypass nightvision -alias nv -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Night Vision"
aapt package -f -M AndroidManifest.xml -S res -I "$JAR" --min-sdk-version 24 --target-sdk-version 34 -F out/unsigned.apk
javac -nowarn -source 8 -target 8 -bootclasspath "$JAR" -d out/classes $(find src -name '*.java')
dalvik-exchange --dex --min-sdk-version=24 --output=out/classes.dex out/classes
(cd out && aapt add unsigned.apk classes.dex >/dev/null)
zipalign -f -p 4 out/unsigned.apk out/aligned.apk
apksigner sign --ks release.keystore --ks-pass pass:nightvision --out out/NightVision.apk out/aligned.apk
apksigner verify --verbose out/NightVision.apk
