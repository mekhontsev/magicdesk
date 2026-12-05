#!/usr/bin/env bash
# Run on the Android/Termux build host after :app:assembleDebug.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the build SDK}
android="$sdk/platforms/android-37/android.jar"
apk="$root/app/build/outputs/apk/debug/app-debug.apk"
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
mkdir "$scratch/classes"
javac -d "$scratch/classes" "$root"/tests/android/jni/*.java
"$sdk/build-tools/37.0.0/d8" --min-api 34 --lib "$android" --output "$scratch/probe.zip" \
    "$scratch"/classes/io/github/mekhontsev/magicdesk/*/*.class
chmod 400 "$scratch/probe.zip"
unzip -q "$apk" lib/arm64-v8a/libXlorie.so lib/arm64-v8a/libmagicdesk_wayland_executor.so -d "$scratch"
probe() {
    CLASSPATH="$scratch/probe.zip" timeout 40 /system/bin/app_process -Xcheck:jni \
        /system/bin "io.github.mekhontsev.magicdesk.$1" "$scratch/lib/arm64-v8a/$2"
}
probe x11.X11Session libXlorie.so
probe wayland.WaylandServer libmagicdesk_wayland_executor.so
