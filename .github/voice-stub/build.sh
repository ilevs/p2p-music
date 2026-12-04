#!/usr/bin/env bash
# Builds voice-stub.apk with the SDK's own tools (no Gradle module for a test fixture). Usage: build.sh <out apk>
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="$(realpath "$1")"
tools="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
jar="$(ls "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)"
work="$(mktemp -d)"
javac -source 8 -target 8 -nowarn -classpath "$jar" -d "$work/classes" "$here"/src/*.java
"$tools/d8" --lib "$jar" --min-api 26 --output "$work" "$work"/classes/io/github/ilevs/peerlude/voicestub/*.class
"$tools/aapt2" link -o "$work/unsigned.apk" -I "$jar" --manifest "$here/AndroidManifest.xml" \
  --min-sdk-version 26 --target-sdk-version 30
(cd "$work" && zip -q unsigned.apk classes.dex)
"$tools/zipalign" -f 4 "$work/unsigned.apk" "$work/aligned.apk"
keytool -genkeypair -keystore "$work/stub.jks" -storepass android -keypass android -alias stub -keyalg RSA \
  -validity 1 -dname CN=stub > /dev/null 2>&1
"$tools/apksigner" sign --ks "$work/stub.jks" --ks-pass pass:android --out "$out" "$work/aligned.apk"
echo "Built $out"
