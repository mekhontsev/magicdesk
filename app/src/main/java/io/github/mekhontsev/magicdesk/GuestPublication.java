package io.github.mekhontsev.magicdesk;

import android.content.Context;
import io.github.mekhontsev.magicdesk.documents.FolderMounts;
import java.io.IOException;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Android owns the grants. An executor reads only its client's published arguments. */
final class GuestPublication {
    private static final HashMap<String,GuestAttachments> active=new HashMap<>();
    private static final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();

    static String scope(CommandExecution execution, String store) {
        if (execution.termux == null) return GuestLaunchSettings.scope(execution, store);
        return GuestLaunchSettings.scope("termux:" + execution.uid + ":" + execution.scope, store);
    }

    static void refresh(Context app, String scope, Consumer<Throwable> failed) {
        worker.execute(() -> {
            try { publish(app, scope, true); }
            catch (Exception error) { failed.accept(error); }
        });
    }

    /** Only Termux launches the standalone CLI without our per-store argument file. */
    static void terminal(Context app, GuestEnvironmentCatalog.Entry entry, Consumer<String> open,
            Consumer<Throwable> failed) {
        if (entry.backend() != DesktopExecBackend.TERMUX) { open.accept(null); return; }
        var commands = new CommandExecution(app, entry.backend());
        String scope = scope(commands, entry.store());
        if (!UsbSettings.enabled(app, scope)) { open.accept(null); return; }
        CommandExecution.dispatch(() -> {
            var accepted = new CompletableFuture<Void>();
            try (var broker = new ExecutorEndpointBroker(app, commands, accepted::completeExceptionally)) {
                var usb = UsbAttachment.open(app, scope, commands.uid, broker.factory);
                if (usb == null) throw new IOException("USB configuration changed");
                try {
                    usb.onAdmission(accepted);
                    app.getMainExecutor().execute(() -> {
                        try { open.accept(usb.name()); }
                        catch (RuntimeException error) { accepted.completeExceptionally(error); }
                    });
                    // EVENT_WAIT: first connection releases the broker; expire an unused launch.
                    accepted.get(60, java.util.concurrent.TimeUnit.SECONDS);
                } finally { usb.retire(); }
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            catch (Exception error) { failed.accept(error); }
        });
    }

    static void initialize(Context app) {
        worker.execute(() -> restore(app,"app:"));
        ShellAccess.addStateListener(snapshot -> {
            worker.execute(() -> {
                try { io.github.mekhontsev.magicdesk.documents.LinuxDocumentsProvider.refreshExecutors(app); }
                catch (RuntimeException error) { android.util.Log.w("AndroidFolders","Cannot refresh Linux roots",error); }
                if (snapshot.isReady()) restore(app,"shell:"+snapshot.uid+":");
            });
        });
    }
    private static void restore(Context app,String prefix) {
        try {
            var scopes=new java.util.HashSet<>(new FolderMounts(app).scopes());
            scopes.addAll(UsbSettings.scopes(app));
            scopes.addAll(app.getSharedPreferences("folder-publication",0).getAll().keySet());
            for (String scope : scopes) if (scope.startsWith(prefix)) {
                try { publish(app,scope,false); }
                catch (Exception e) { android.util.Log.w("GuestPublication","Cannot restore "+scope,e); }
            }
        } catch (IOException e) { android.util.Log.w("AndroidFolders","Cannot read folder catalog",e); }
    }
    static synchronized void publish(Context app,String scope,boolean changed) throws Exception {
        var old=active.get(scope);
        if (!changed && old!=null && old.healthy()) return;
        var pending=app.getSharedPreferences("folder-publication",0);
        if (!pending.edit().putBoolean(scope,true).commit()) throw new IOException("Cannot save publication state");
        if (old!=null) { active.remove(scope); old.retire(); }
        var settings=new GuestLaunchSettings(app,scope);
        var execution=settings.execution;
        GuestAttachments lease=null;
        String suffix=".bindings."+app.getApplicationInfo().uid;
        try (var session=execution.session("",false)) {
            // A partial or failed reconfiguration must not silently omit a required mount.
            settings.write(session,suffix,"");
            lease=new GuestAttachments(app,scope,execution.uid,execution.endpointFactory());
            var arguments=lease.arguments();
            if (arguments.isEmpty()) {
                settings.write(session,suffix,null);
            } else {
                settings.write(session,suffix,String.join("\n",arguments)+"\nend\n");
                active.put(scope,lease); lease=null;
            }
            pending.edit().remove(scope).apply();
        } finally { if (lease!=null) lease.close(); }
    }
    static String arguments() {
        return """
                md_bindings="$md_launch_file.bindings.${MAGICDESK_COMMAND_UID:?Open a new MagicDesk console}"
                if [ -f "$md_bindings" ]; then
                    md_end=
                    while IFS= read -r md_opt; do
                        case "$md_opt" in
                          end) md_end=1; break ;;
                          --bind-fuse|--bind-fuse-ro)
                            IFS= read -r md_peer && IFS= read -r md_target || break
                            set -- "$md_opt" "$md_peer" "$md_target" "$@" ;;
                          --usb-provider)
                            IFS= read -r md_peer && [ -n "$md_peer" ] || break
                            set -- "$md_opt" "$md_peer" "$@" ;;
                          *) break ;;
                        esac
                    done < "$md_bindings"
                    [ "$md_end" = 1 ] || { echo 'Android providers are unavailable' >&2; exit 1; }
                fi
                """;
    }
}
