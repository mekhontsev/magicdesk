package io.github.mekhontsev.magicdesk;

import android.content.Context;
import io.github.mekhontsev.magicdesk.documents.PhoneStorage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/** Each executor owns its launch files; their identity follows the store, not its display name. */
final class GuestLaunchSettings implements PhoneStorage.Settings {
    static final String DIR=".magicdesk-launch";
    final CommandExecution execution;
    final Path store;
    private final String directory,base,storageSuffix;
    static String scope(Context context,GuestEnvironmentCatalog.Entry entry) {
        return scope(new CommandExecution(context,entry.backend()), entry.store());
    }

    static String scope(CommandExecution execution, String store) {
        return scope(execution.scope, store);
    }

    static String scope(String executor, String store) {
        return executor + ":" + Path.of(store).normalize();
    }

    static GuestSessionSettings sessions(Context context, CommandExecution execution, String store) {
        return new GuestSessionSettings(context, scope(execution, store));
    }
    GuestLaunchSettings(Context context,String scope) throws IOException {
        String[] parts=scope.split(":",3);
        if (parts.length!=3) throw new IOException("Invalid Linux instance");
        store=Path.of(parts[2]);
        if (!store.isAbsolute() || !store.normalize().toString().equals(parts[2]) || store.getFileName()==null
                || !UUID.fromString(store.getFileName().toString()).toString().equals(store.getFileName().toString()))
            throw new IOException("Invalid Linux instance store");
        execution=new CommandExecution(context,switch(parts[0]) {
            case "app" -> DesktopExecBackend.APP; case "shell" -> DesktopExecBackend.SHELL;
            default -> throw new IOException("Unsupported Linux executor");
        });
        if (!execution.scope.equals(parts[0]+":"+parts[1])) throw new IOException("Linux executor identity changed");
        directory=ShellCommandLine.quote(execution.paths().root()+"/"+DIR+store.getParent());
        base=directory+"/"+store.getFileName();
        // Shell has one HOME across Android profiles. Consent belongs to the client package.
        storageSuffix=".storage."+context.getApplicationInfo().uid;
    }
    private static String run(ShellCommandSession session,String command) throws IOException {
        var r=session.execute(command);
        if (r.exitCode()!=0) throw new IOException("Cannot access Linux launch settings: "+r.output());
        return r.output();
    }
    void write(ShellCommandSession session,String suffix,String data) throws IOException {
        if (data==null) run(session,"rm -f -- "+base+suffix);
        else run(session,"(umask 077; mkdir -p -- "+directory+" && t=$(mktemp "+directory+
                "/.new.XXXXXXXX) || exit 1; trap 'rm -f -- \"$t\"' EXIT; printf '%s' "+
                ShellCommandLine.quote(data)+" > \"$t\" && mv -f -- \"$t\" "+base+suffix+")");
    }
    @Override public boolean needsAppGrant() { return execution.backend == DesktopExecBackend.APP; }

    private static final String READ_STORAGE = """
            md_access=OFF
            if [ -f "$md_storage_file" ]; then
                md_extra=
                { IFS= read -r md_access && ! IFS= read -r md_extra && [ -z "$md_extra" ]; } < "$md_storage_file" ||
                    { echo 'Incomplete phone storage setting' >&2; exit 1; }
                case "$md_access" in
                    READ_ONLY|READ_WRITE) ;;
                    *) echo 'Invalid phone storage setting' >&2; exit 1 ;;
                esac
            fi
            """;

    @Override public PhoneStorage phoneStorage() throws IOException {
        try (var session=execution.session("",false)) {
            String mode=run(session,"(md_storage_file="+base+storageSuffix+"\n"+READ_STORAGE+"echo \"$md_access\")");
            return PhoneStorage.valueOf(mode.strip());
        }
    }

    @Override public void phoneStorage(PhoneStorage mode) throws IOException {
        try (var session=execution.session("",false)) {
            write(session,storageSuffix,mode==PhoneStorage.OFF ? null : mode.name()+"\n");
        }
    }

    private static String storageArguments() {
        return """
                md_storage_file="$md_launch_file.storage.${MAGICDESK_COMMAND_UID:?Open a new MagicDesk console}"
                """+READ_STORAGE+String.format(java.util.Locale.ROOT, """
                case "$md_access" in
                    READ_ONLY) set -- --magicdesk-phone-storage %s %s "$@" ;;
                    READ_WRITE) set -- --magicdesk-phone-storage %s %s "$@" ;;
                esac
                """, PhoneStorage.READ_ONLY.option, PhoneStorage.TARGET,
                        PhoneStorage.READ_WRITE.option, PhoneStorage.TARGET);
    }

    GuestNetworkProfile network() throws IOException {
        try (var session=execution.session("",false)) {
            String value=run(session,"if [ -f "+base+".network ]; then cat -- "+base+".network; else printf 'host\\nend\\n'; fi");
            return GuestNetworkProfile.fromSettings(value);
        }
    }
    void network(GuestNetworkProfile profile) throws IOException {
        try (var session=execution.session("",false)) {
            write(session,".network",profile.equals(GuestNetworkProfile.HOST) ? null : profile.settings());
        }
    }
    static String arguments() {
        return "md_launch_root=\"${MAGICDESK_ROOT:-$HOME}/"+DIR+"\"\n"+"""
                if [ -d "$md_launch_root" ]; then
                    case "$md_store" in */*|.|..) ;; *)
                        md_store=$(md_parent=; md_cli path "$md_store") || exit $?
                        md_selected= ;;
                    esac
                    md_launch_store=${md_store%/}
                    case "$md_launch_store/" in /*/../*|*/./*|*//*|[!/]*) md_launch_store=$(realpath -- "$md_store") || exit 1;; esac
                    md_launch_file="$md_launch_root$md_launch_store"
                """+GuestPublication.arguments()+storageArguments()+"""
                    if [ -f "$md_launch_file.network" ]; then
                        md_end=
                        {
                            IFS= read -r md_mode || exit 1
                            case "$md_mode" in none|bridge) ;; *) echo 'Invalid Linux network mode' >&2; exit 1;; esac
                            set -- --magicdesk-default-network "$md_mode" "$@"
                            while IFS= read -r md_rule; do
                                case "$md_rule" in end) md_end=1; break;; esac
                                set -- --magicdesk-default-publish "$md_rule" "$@"
                            done
                        } < "$md_launch_file.network"
                        [ "$md_end" = 1 ] || { echo 'Incomplete Linux network settings' >&2; exit 1; }
                    fi
                fi
                """;
    }
}
