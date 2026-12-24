package io.github.mekhontsev.magicdesk;

/** Host services decorate launches. The native CLI owns command syntax and catalog output. */
public final class GuestRuntimeCommand {
    public static final String LIBRARIES_ENV = "MAGICDESK_GUEST_LIBRARIES";
    static final String PREPARE = String.format(java.util.Locale.ROOT, """
            md_prepared=$(CLASSPATH="${MAGICDESK_COMMAND_APK:?Open a new MagicDesk console}" %s) || exit $?
            """, AppProcessCommand.invocation(GuestRuntimeMain.class.getName(),
                    "\"$md_guest\" \"${MAGICDESK_RUNTIME:?Missing shell runtime}/guest-runtime\" "
                            + "\"$md_root\" \"${1-}\" \"${2-}\" \"${md_runtime-}\"")) + """
            eval "$md_prepared"
            """;
    public static final String BODY = """
            unset LD_PRELOAD LD_LIBRARY_PATH
            export SHROOT_LIBRARY="${SHROOT_LIBRARY:-$HOME/linux}"
            md_selected= md_runtime= md_parent= md_exclusive=
            while [ "$#" -ge 2 ] && [ -n "$2" ]; do
                case "$1" in
                  --library) [ -z "$md_selected" ] || break; md_selected=$2 ;;
                  --runtime) [ -z "$md_runtime" ] || break; md_runtime=$2 ;;
                  --parent-pid) [ -z "$md_parent" ] || break; md_parent=$2 ;;
                  *) break ;;
                esac
                shift 2
            done
            md_root=${md_selected:-$SHROOT_LIBRARY}
            md_launch() { exec "${MAGICDESK_COMMAND_BRIDGE:?Missing command bridge}" --shroot "$md_commands" "$@"; }
            md_cli() {
                [ -z "$md_selected" ] || set -- --library "$md_selected" "$@"
                [ -z "$md_runtime" ] || set -- --runtime "$md_runtime" "$@"
                [ -z "$md_parent" ] || set -- --parent-pid "$md_parent" "$@"
                if [ "$md_bridged" = yes ]; then md_launch "$md_guest/libshroot_cli.so" "$@"; fi
                if [ -n "$md_exclusive" ]; then
                    exec "$MAGICDESK_COMMAND_BRIDGE" --store-access "$md_exclusive" "$md_guest/libshroot_cli.so" "$@"
                fi
                exec "$md_guest/libshroot_cli.so" "$@"
            }
            md_bridged=no
            md_guest="${MAGICDESK_GUEST_LIBRARIES:?Shroot is unavailable}"
            # Host programs never enter the store or need a prepared guest runtime.
            if [ "${1-}" = exec ]; then
                case "${2-}" in
                  --host|--host=*) unset MAGICDESK_EXEC_ROOT; md_cli "$@" ;;
                esac
            fi
            # Saved desktop entries use "image login|exec" with an absolute instance path.
            if [ "${1-}" = image ]; then
                case "${2-}" in login|exec) case "${3-}" in /*) shift ;; esac ;; esac
                [ "$1" != image ] || { echo 'Expected: shroot image login|exec /absolute/instance' >&2; exit 125; }
            fi
            if [ -x "$md_guest/libshroot_cli.so" ]; then
                case "${1-}" in
                  --print-library|--help|--version) md_cli "$@" ;;
                  run|exec|login) if [ "$#" = 2 ] && [ "$2" = --help ]; then md_cli "$@"; fi ;;
                esac
            fi
            """ + PREPARE + """
            case "${1-}" in
              run|exec|login)
                [ "$#" -ge 2 ] && [ "$2" != --help ] || md_cli "$@"
                md_action=$1; md_store=$2; shift 2
                case "$md_store" in
                  */*|.|..) [ -z "$md_selected" ] || md_cli "$md_action" "$md_store" "$@" ;;
                esac
            """ + GuestLaunchSettings.arguments() + VenusEnvironment.arguments() + LinuxAudioEnvironment.shrootArguments()
                + GamepadWire.shrootArguments() + TerminalFilesEnvironment.shrootArguments() + """
                md_bridged=yes; md_cli "$md_action" "$md_store" "$@" ;;
              --store)
            """ + VenusEnvironment.arguments() + LinuxAudioEnvironment.shrootArguments() + GamepadWire.shrootArguments()
                + TerminalFilesEnvironment.shrootArguments() + """
                md_launch "$md_guest/libshroot_guest_run.so" "$@" ;;
              help|-h) set -- --help ;;
            esac
            md_cli "$@"
            """;
    private GuestRuntimeCommand() { }
}
