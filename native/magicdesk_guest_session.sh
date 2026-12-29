set -eu
md_protocol=$1
shift
case "$md_protocol" in
    x11|x11-routed) XDG_SESSION_TYPE=x11 ;;
    wayland) XDG_SESSION_TYPE=wayland ;;
    *) printf 'Unknown graphical protocol: %s\n' "$md_protocol" >&2; exit 2 ;;
esac
[ "$#" -gt 0 ] || exit 2
XDG_RUNTIME_DIR=$(umask 077; mktemp -d /tmp/magicdesk-runtime.XXXXXX)
export XDG_RUNTIME_DIR XDG_SESSION_TYPE

if [ "${MAGICDESK_SHROOT_VENUS:-}" = 1 ]; then
    . /etc/profile.d/magicdesk-graphics.sh
    md_gpu=$(LD_PRELOAD=/etc/magicdesk-helpers/libmagicdesk_venus_probe.so /bin/sh -c 'exit 125') || {
        printf '%s\n' 'MagicDesk Venus: guest driver initialization failed; check ARM64 glibc, Vulkan loader and display libraries.' >&2
        exit 1
    }
    printf '%s\n' "$md_gpu" >&2
fi

# /proc encodes whitespace and backslashes as octal escapes. Keep the encoded
# records until each helper invocation; never evaluate mount-table content.
md_session_mounts() {
    # Match the encoded directory in one buffered pass rather than asking a
    # shell to read a non-seekable proc file one character at a time.
    LC_ALL=C awk '
        function decode(path,   result, n) {
            while (match(path, /\\[0-7][0-7][0-7]/)) {
                n = RSTART
                result = result substr(path, 1, n-1) sprintf("%c",
                    64*substr(path,n+1,1) + 8*substr(path,n+2,1) + substr(path,n+3,1))
                path = substr(path, n+4)
            }
            return result path
        }
        BEGIN { root = ENVIRON["XDG_RUNTIME_DIR"]; prefix = root "/" }
        { path = index($2, "\\") ? decode($2) : $2 }
        path == root || index(path, prefix) == 1 { print $2, $3 }
    ' < /proc/self/mounts
}
md_session_cleanup() {
    md_mounts=$(md_session_mounts) || return
    # Reverse path order puts nested mounts before their parents.
    printf '%s\n' "$md_mounts" | LC_ALL=C sort -r |
    while IFS=' ' read -r md_path md_type; do
        [ -n "$md_path" ] || continue
        md_target=$(printf '%b.' "$md_path") || exit
        md_target=${md_target%.}
        case "$md_type" in
            fuse|fuse.*|fuseblk)
                if command -v fusermount3 >/dev/null 2>&1; then
                    fusermount3 -u -z -- "$md_target" 2>/dev/null || :
                elif command -v fusermount >/dev/null 2>&1; then
                    fusermount -u -z -- "$md_target" 2>/dev/null || :
                else
                    umount -l -- "$md_target" 2>/dev/null || :
                fi ;;
            *) umount -l -- "$md_target" 2>/dev/null || : ;;
        esac
    done
    # A daemon may have unmounted concurrently. Check the outcome,
    # not a helper's error for a mount that has already disappeared.
    md_mounts=$(md_session_mounts) || return
    if [ -n "$md_mounts" ]; then
        printf 'MagicDesk: runtime mounts remain; retaining %s\n' "$XDG_RUNTIME_DIR" >&2
        return 1
    fi
    if [ -e "$XDG_RUNTIME_DIR" ] || [ -L "$XDG_RUNTIME_DIR" ]; then
        find "$XDG_RUNTIME_DIR" -xdev -depth -delete
    fi
}
md_session_exit() {
    md_status=$?
    trap - EXIT
    if ! md_session_cleanup; then
        printf 'MagicDesk: runtime cleanup failed: %s\n' "$XDG_RUNTIME_DIR" >&2
        [ "$md_status" -ne 0 ] || md_status=1
    fi
    # Login-shell logout hooks belong to the distribution, not our strict script.
    set +eu
    exit "$md_status"
}
trap md_session_exit EXIT

if [ -n "${MAGICDESK_ANDROID:-}" ] && "$MAGICDESK_ANDROID" --menu "$XDG_RUNTIME_DIR"; then
    export PATH="$XDG_RUNTIME_DIR/android/bin:$PATH"
    export MAGICDESK_ANDROID_MENU="$XDG_RUNTIME_DIR/android"
    export XDG_CONFIG_DIRS="$XDG_RUNTIME_DIR/android:${XDG_CONFIG_DIRS:-/etc/xdg}"
    export XDG_DATA_DIRS="$XDG_RUNTIME_DIR/android:${XDG_DATA_DIRS:-/usr/local/share:/usr/share}"
fi

# Activated D-Bus services must inherit the same authority as the client.
if [ "$md_protocol" = x11-routed ]; then
    : "${MAGICDESK_X11_AUTHORITY:?Missing X11 authority}"
    export XAUTHORITY="$XDG_RUNTIME_DIR/Xauthority"
    printf '%s' "$MAGICDESK_X11_AUTHORITY" | base64 -d > "$XAUTHORITY"
    unset MAGICDESK_X11_AUTHORITY
fi
if [ "$1" = --login ]; then
    # The login profile ran before menu setup. A connected terminal owns its optional bus.
    shift
    [ "$#" -gt 0 ] || exit 2
    "$@"
elif [ -n "${MAGICDESK_AUTOMATION_HELPER:-}" ] && [ -n "${MAGICDESK_AUTOMATION_SOCKET:-}" ] && [ -n "${MAGICDESK_AUTOMATION_TOKEN:-}" ]; then
    dbus-run-session -- "$MAGICDESK_AUTOMATION_HELPER" --automation "$@"
else
    dbus-run-session -- "$@"
fi
