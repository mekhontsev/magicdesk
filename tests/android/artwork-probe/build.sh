#!/usr/bin/env bash
# Build a disposable, permissionless test package from the exact debug APK dex.
# After :app:assembleDebug, install the printed APK, run:
# adb shell am instrument -w io.github.mekhontsev.magicdesk.test.artwork/io.github.mekhontsev.magicdesk.LinuxArtworkProbe
# Expect artwork=PASS, then uninstall io.github.mekhontsev.magicdesk.test.artwork.
set -euo pipefail
root=$(cd "$(dirname "$0")/../../.." && pwd)
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the Android build SDK}
platform="$sdk/platforms/android-37/android.jar"
tools="$sdk/build-tools/37.0.0"
app="$root/app/build/outputs/apk/debug/app-debug.apk"
classes="$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
out="$root/build/artwork-probe.apk"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
mkdir classes dex
javac -cp "$platform:$classes" -d classes "$root/tests/android/LinuxArtworkProbe.java"
"$tools/d8" --min-api 34 --lib "$platform" --classpath "$classes" --output dex classes/io/github/mekhontsev/magicdesk/*.class
unzip -q "$app" 'classes*.dex'
existing=(classes*.dex)
mv dex/classes.dex "classes$((1+${#existing[@]})).dex"
"$tools/aapt2" link -I "$platform" --manifest "$root/tests/android/artwork-probe/AndroidManifest.xml" -o probe.apk
zip -q -0 probe.apk classes*.dex
"$tools/zipalign" -f 4 probe.apk aligned.apk
"$tools/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --out "$out" aligned.apk
printf '%s\n' "$out"
