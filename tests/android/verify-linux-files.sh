#!/usr/bin/env bash
# Android/Termux: a disposable image and the same helper binaries as the APK.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the build SDK}
android="$sdk/platforms/android-37/android.jar"
classes="$root/connection-runtime/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
app="$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
mkdir -p "$scratch/classes" "$scratch/root/projects" "$scratch/root/tmp" "$scratch/tmp"
javac -cp "$android:$classes:$app" -d "$scratch/classes" "$root/tests/android/LinuxFilesProbe.java" \
    "$root/tests/android/LinuxStoreBridgeProbe.java"
probe="$scratch/classes/io/github/mekhontsev/magicdesk"
"$sdk/build-tools/37.0.0/d8" --min-api 30 --lib "$android" --classpath "$classes" --classpath "$app" \
    --output "$scratch/probe.zip" "$probe/"*.class "$probe/documents/"*.class
install -m 400 "$root/app/build/outputs/apk/debug/app-debug.apk" "$scratch/app.apk"
chmod 400 "$scratch/probe.zip"
unzip -qj "$scratch/app.apk" 'lib/arm64-v8a/libshroot_*.so' 'lib/arm64-v8a/libmagicdesk_guest_files.so' \
    'lib/arm64-v8a/libmagicdesk_command_*.so' 'lib/arm64-v8a/libmagicdesk_mksh.so' -d "$scratch/lib"
chmod 500 "$scratch/lib/"*.so
tar -cf "$scratch/root.tar" -C "$scratch/root" projects tmp
cli=("$scratch/lib/libshroot_cli.so" --library "$scratch/library one")
export HOME="$scratch" TMPDIR="$scratch/tmp"
unset SHROOT_LIBRARY
"${cli[@]}" install "$scratch/root.tar" --rootfs --name probe
store=$("${cli[@]}" path probe)
CLASSPATH="$scratch/probe.zip:$scratch/app.apk" timeout 45 /system/bin/app_process \
    /system/bin io.github.mekhontsev.magicdesk.AppProcessCommand io.github.mekhontsev.magicdesk.documents.LinuxFilesProbe "$scratch" "$store"
