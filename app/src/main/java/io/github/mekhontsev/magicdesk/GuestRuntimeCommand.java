package io.github.mekhontsev.magicdesk;

/** Host services decorate launches. The native CLI owns command syntax and catalog output. */
public final class GuestRuntimeCommand {
    public static final String LIBRARIES_ENV = "MAGICDESK_GUEST_LIBRARIES";
    public static final String BODY = """
            unset LD_PRELOAD LD_LIBRARY_PATH
            export SHROOT_LIBRARY="${SHROOT_LIBRARY:-$HOME/linux}"
            md_selected= md_runtime= md_parent=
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
                exec "$md_guest/libshroot_cli.so" "$@"
            }
            md_android() {
                CLASSPATH="$MAGICDESK_COMMAND_APK" /system/bin/app_process / io.github.mekhontsev.magicdesk.MagicDeskCli linux --library "$md_root" "$@"
            }
            md_bridged=no
            md_guest="${MAGICDESK_GUEST_LIBRARIES:?Shroot is unavailable}"
            if [ -x "$md_guest/libshroot_cli.so" ]; then
                case "${1-}" in
                  --print-library|--help|--version) md_cli "$@" ;;
                  run|exec|login) if [ "$#" = 2 ] && [ "$2" = --help ]; then md_cli "$@"; fi ;;
                esac
            fi
            md_prepared=$(CLASSPATH="${MAGICDESK_COMMAND_APK:?Open a new MagicDesk console}" /system/bin/app_process / io.github.mekhontsev.magicdesk.GuestRuntimeMain "${MAGICDESK_GUEST_LIBRARIES:?Shroot is unavailable}" "${MAGICDESK_RUNTIME:?Missing shell runtime}/guest-runtime" "$md_root" "${1-}") || exit $?
            eval "$md_prepared"
            case "${1-}" in
              image) shift
                case "${1-}" in run|exec|login|backup|remove|resolver)
                    if [ "$#" -ge 2 ]; then
                        md_action=$1; md_store=$2; shift 2
                        case "$md_store" in ''|*/*) ;; *) md_store=./$md_store ;; esac
                        set -- "$md_action" "$md_store" "$@"
                    fi ;;
                esac ;;
            esac
            case "${1-}" in
              run|exec|login)
                [ "$#" -ge 2 ] && [ "$2" != --help ] || md_cli "$@"
                md_action=$1; md_store=$2; shift 2
                case "$md_store" in
                  */*|.|..) [ -z "$md_selected" ] || md_cli "$md_action" "$md_store" "$@" ;;
                esac
                "$md_guest/libshroot_guest_supervisor.so" "$md_guest/libshroot_guest_bootstrap.so" --probe >/dev/null || exit $?
            """ + GuestLaunchSettings.arguments() + LinuxAudioEnvironment.shrootArguments()
                + GamepadWire.shrootArguments() + TerminalFilesEnvironment.shrootArguments() + """
                md_bridged=yes; md_cli "$md_action" "$md_store" "$@" ;;
              dns) md_android "$@"; exit $? ;;
              install)
                md_translate=no
                for md_arg do [ "$md_arg" != --dns ] || md_translate=yes; done
                [ "$md_translate" = yes ] || md_cli "$@"
                # Published recipes may request Android DNS. Preserve native arguments,
                # including option-looking values, and leave validation to the CLI.
                shift
                [ "$#" -gt 0 ] || md_cli install
                md_source=$1; shift; md_n=$#; md_dns=; md_resolver=
                while [ "$md_n" -gt 0 ]; do
                    md_opt=$1; shift; md_n=$((md_n - 1))
                    case "$md_opt" in
                      --oci|--rootfs) set -- "$@" "$md_opt"; continue ;;
                    esac
                    if [ "$md_n" = 0 ]; then set -- "$@" "$md_opt"; break; fi
                    md_value=$1; shift; md_n=$((md_n - 1))
                    case "$md_opt" in
                      --dns) [ -z "$md_dns" ] && [ -n "$md_value" ] || exit 125; md_dns=$md_value ;;
                      *) case "$md_opt" in --resolver|--replace-resolver) md_resolver=1 ;; esac
                         set -- "$@" "$md_opt" "$md_value" ;;
                    esac
                done
                if [ -n "$md_dns" ]; then
                    [ -z "$md_resolver" ] || { echo 'Select either --dns or literal resolver contents' >&2; exit 125; }
                    if [ "$md_dns" != preserve ]; then
                        md_contents=$(md_android dns --print "$md_dns") || exit $?
                        set -- "$@" --resolver "$md_contents"
                    fi
                fi
                md_cli install "$md_source" "$@" ;;
              --import) exec "$md_guest/libshroot_guest_service.so" "$@" ;;
              --store)
                "$md_guest/libshroot_guest_supervisor.so" "$md_guest/libshroot_guest_bootstrap.so" --probe >/dev/null || exit $?
            """ + LinuxAudioEnvironment.shrootArguments() + GamepadWire.shrootArguments()
                + TerminalFilesEnvironment.shrootArguments() + """
                md_launch "$md_guest/libshroot_guest_run.so" "$@" ;;
              help|-h) set -- --help ;;
            esac
            md_cli "$@"
            """;
    private GuestRuntimeCommand() { }
}
