#!/usr/bin/env bash
# Exercise Binder transport, command completion and ICU using the packaged classes on ART.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the build SDK}
android="$sdk/platforms/android-37/android.jar"
classes="$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
mkdir "$scratch/classes"
javac -cp "$android:$classes" -d "$scratch/classes" "$root/tests/android/"{BinderInventoryProbe,OneShotCommandProbe}.java
"$sdk/build-tools/37.0.0/d8" --min-api 34 --lib "$android" --classpath "$classes" \
    --output "$scratch/probe.zip" "$scratch/classes/io/github/mekhontsev/magicdesk/"*.class
install -m 400 "$root/app/build/outputs/apk/debug/app-debug.apk" "$scratch/app.apk"
chmod 400 "$scratch/probe.zip"
CLASSPATH="$scratch/probe.zip:$scratch/app.apk" timeout 40 /system/bin/app_process \
    /system/bin io.github.mekhontsev.magicdesk.AppProcessCommand io.github.mekhontsev.magicdesk.BinderInventoryProbe
CLASSPATH="$scratch/probe.zip:$scratch/app.apk" timeout 15 /system/bin/app_process \
    /system/bin io.github.mekhontsev.magicdesk.AppProcessCommand io.github.mekhontsev.magicdesk.OneShotCommandProbe
