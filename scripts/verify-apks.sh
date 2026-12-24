#!/usr/bin/env sh
set -eu

if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    printf 'Usage: %s CORE_APK [KERNEL_FIXES_APK]\n' \
        "$0" >&2
    exit 2
fi

core_apk=$1
kernel_fixes_apk=${2-}

if [ ! -f "$core_apk" ]; then
    printf 'Missing APK: %s\n' "$core_apk" >&2
    exit 1
fi

core_contents=$(unzip -Z1 "$core_apk")
project_dir=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)

unsupported_abis=$(printf '%s\n' "$core_contents" \
    | awk -F/ '$1 == "lib" && NF == 3 && $2 != "arm64-v8a" {print $2}' \
    | sort -u)
if [ -n "$unsupported_abis" ]; then
    printf 'Core APK contains unsupported native ABIs: %s\n' "$unsupported_abis" >&2
    exit 1
fi

require_library() {
    if ! printf '%s\n' "$core_contents" | grep -Fxq "lib/arm64-v8a/$1"; then
        printf 'Core APK is missing %s\n' "$1" >&2
        exit 1
    fi
}

require_library libXlorie.so
for library in libepoxy.so libvirglrenderer.so libvirgl_render_server.so; do
    require_library "$library"
done
while IFS= read -r library; do
    require_library "$library"
done < "$project_dir/audio-runtime/native-libraries.txt"

for helper in uinput_bridge pty_bridge mksh curl ssh service_launcher process_signal screenrecord guest_files command_client command_bridge linux_settings \
        descriptors window_x11 window_wayland window_frames \
        wayland_executor wayland_client graphics_host venus_server venus_icd venus_probe; do
    require_library "libmagicdesk_$helper.so"
done

for helper in guest_bootstrap guest_supervisor guest_run guest_service guest_image guest_native cli; do
    require_library "libshroot_$helper.so"
done

if printf '%s\n' "$core_contents" | grep -Eq 'libmagicdesk_(shroot|guest_(bootstrap|supervisor|run|service|image))\.so$'; then
    printf 'Core APK contains retired Shroot helper names\n' >&2
    exit 1
fi

if printf '%s\n' "$core_contents" | grep -q '\.ko$'; then
    printf 'Core APK must not contain a kernel module\n' >&2
    exit 1
fi

if [ -n "$kernel_fixes_apk" ]; then
    if [ ! -f "$kernel_fixes_apk" ]; then
        printf 'Missing APK: %s\n' "$kernel_fixes_apk" >&2
        exit 1
    fi

    reviewed_module="$project_dir/kernel-fixes/src/main/res/raw/dp_mode_reset.ko"
    kernel_fixes_contents=$(unzip -Z1 "$kernel_fixes_apk")

    module_entries=$(printf '%s\n' "$kernel_fixes_contents" \
        | grep '\.ko$' || true)
    if [ "$(printf '%s\n' "$module_entries" | grep -c .)" -ne 1 ]; then
        printf 'Kernel fixes APK must contain exactly one kernel module\n' >&2
        exit 1
    fi

    packaged_hash=$(unzip -p "$kernel_fixes_apk" "$module_entries" \
        | sha256sum | cut -d ' ' -f 1)
    reviewed_hash=$(sha256sum "$reviewed_module" | cut -d ' ' -f 1)
    if [ "$packaged_hash" != "$reviewed_hash" ]; then
        printf 'Packaged kernel module differs from the reviewed binary\n' >&2
        exit 1
    fi

    if printf '%s\n' "$kernel_fixes_contents" \
            | grep -Eq 'lib(magicdesk|shroot)_.*\.so$'; then
        printf 'Kernel fixes APK must not contain a shell helper\n' >&2
        exit 1
    fi
fi

printf 'APK boundaries verified.\n'
