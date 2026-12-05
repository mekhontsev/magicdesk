#!/usr/bin/env sh
# Run in Termux after :app:assembleDebug. An optional APK selects the managed runtime under test.
set -eu
root=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME to the Android SDK}}
platform="$sdk/platforms/android-37/android.jar"
d8="$sdk/build-tools/37.0.0/d8"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
common=build/intermediates/compile_library_classes_jar/debug/bundleLibCompileToJarDebug/classes.jar
x11="$root/x11-runtime/$common"
host="$root/hosted-runtime/$common"
mkdir "$tmp/classes"
javac -cp "$platform:$x11:$host" -d "$tmp/classes" "$root/x11-runtime/tests/ConnectionContent.java"
"$d8" --min-api 34 --lib "$platform" --classpath "$x11" --classpath "$host" \
    --output "$tmp/test.zip" "$tmp/classes/io/github/mekhontsev/magicdesk/x11/"*.class
apk=${1:-$root/app/build/outputs/apk/debug/app-debug.apk}
install -m 400 "$apk" "$tmp/app.apk"
chmod 400 "$tmp/test.zip"
lib="$root/x11-runtime/build/native"
CLASSPATH="$tmp/test.zip:$tmp/app.apk" LD_LIBRARY_PATH="$lib" \
    timeout 15 /system/bin/app_process "-Djava.library.path=$lib" /system/bin \
    io.github.mekhontsev.magicdesk.x11.ConnectionContent
