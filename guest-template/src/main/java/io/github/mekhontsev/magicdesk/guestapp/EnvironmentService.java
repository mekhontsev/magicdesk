package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.documents.LocalLinuxCommand;
import io.github.mekhontsev.magicdesk.ByteStreams;
import io.github.mekhontsev.magicdesk.CapsuleType;
import io.github.mekhontsev.magicdesk.NativeShell;
import io.github.mekhontsev.magicdesk.RuntimeDataPaths;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.terminal.TerminalSessionClient;
import io.github.mekhontsev.magicdesk.ConsoleTerminalInputConnection;
import io.github.mekhontsev.magicdesk.NativePtyProcess;
import io.github.mekhontsev.magicdesk.OperationResources;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;

/** Owns this APK's processes and data. Activity and MagicDesk lifetimes are irrelevant. */
public final class EnvironmentService extends Service implements ConsoleTerminalInputConnection.Session {
    final class Connection extends Binder { EnvironmentService service() { return EnvironmentService.this; } }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService work = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.ExecutorService input = Executors.newSingleThreadExecutor();
    private NativePtyProcess terminal;
    private final OperationResources lifetime=new OperationResources();
    private OperationResources operation;
    private volatile boolean closed;
    private TerminalEmulator emulator;
    private boolean opened;
    private CapsuleType type;
    private String hostPackage;
    private CapsuleProfile running;
    private HostConnection host;
    private CapsuleConnection link=CapsuleConnection.NONE;
    private boolean showOnResume;
    private boolean archiving;
    private OperationResources.Slot hostOwner;
    private long hostGeneration;
    interface Observer {
        void stateChanged();
        void screenChanged();
    }
    Observer observer;
    String status = "";

    @Override public void onCreate() {
        super.onCreate();
        try (var input=getAssets().open("environment.json")) {
            byte[] bytes=ByteStreams.readUpTo(input,65537);
            if (bytes.length>65536) throw new IOException("Oversized capsule configuration");
            var config=new org.json.JSONObject(new String(bytes,java.nio.charset.StandardCharsets.UTF_8));
            type=CapsuleType.fromConfiguration(config);
            hostPackage=config.getString("hostPackage");
        } catch (IOException | org.json.JSONException invalid) {
            throw new IllegalStateException("Invalid capsule APK",invalid);
        }
        var notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("linux", getString(R.string.capsule_session), NotificationManager.IMPORTANCE_LOW));
        var show = PendingIntent.getActivity(this,0,new Intent(this,EnvironmentActivity.class),PendingIntent.FLAG_IMMUTABLE);
        var stop = PendingIntent.getService(this,1,new Intent(this,EnvironmentService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
        startForeground(1,new Notification.Builder(this,"linux").setSmallIcon(R.drawable.launcher_icon)
                .setContentTitle(getApplicationInfo().loadLabel(getPackageManager())).setContentText(getString(R.string.capsule_session))
                .setContentIntent(show).setOngoing(true).addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_menu_close_clear_cancel),
                        getString(R.string.capsule_stop),stop).build()).build());
        emulator = new TerminalEmulator(new TerminalOutput() {
            @Override public void write(byte[] bytes,int offset,int count) { writePty(bytes,offset,count); }
            @Override public void titleChanged(String old,String value) { }
            @Override public void onCopyTextToClipboard(String text) { }
            @Override public void onPasteTextFromClipboard() { }
            @Override public void onBell() { }
            @Override public void onColorsChanged() { } // The completed append invalidates the screen.
        },80,24,8,16,2000,new TerminalSessionClient() {
            @Override public void onTerminalCursorStateChange(boolean state) { }
            @Override public Integer getTerminalCursorStyle() { return 0; }
            @Override public void logError(String tag,String text) { android.util.Log.e(tag,text); }
            @Override public void logWarn(String tag,String text) { android.util.Log.w(tag,text); }
            @Override public void logInfo(String tag,String text) { android.util.Log.i(tag,text); }
            @Override public void logDebug(String tag,String text) { android.util.Log.d(tag,text); }
            @Override public void logVerbose(String tag,String text) { android.util.Log.v(tag,text); }
            @Override public void logStackTraceWithMessage(String tag,String text,Exception error) { android.util.Log.e(tag,text,error); }
            @Override public void logStackTrace(String tag,Exception error) { android.util.Log.e(tag,"Terminal",error); }
        });
    }

    @Override public IBinder onBind(Intent intent) { return new Connection(); }
    @Override public int onStartCommand(Intent intent,int flags,int id) {
        if (intent != null && "stop".equals(intent.getAction())) { shutdown(); stopSelf(); }
        return START_NOT_STICKY;
    }
    RuntimeDataPaths paths() { return new RuntimeDataPaths(getDataDir().toPath()); }
    Path store() { return paths().linux(); }
    boolean linux() { return type==CapsuleType.LINUX; }
    boolean initialized() {
        return Files.isDirectory(linux() ? store() : paths().nativeRoot(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }
    CapsuleProfile defaults() { return CapsuleProfile.read(this,type); }
    CapsuleProfile running() { return running; }
    boolean active() { return operation != null; }
    boolean closed() { return closed; }
    boolean connected() { return link.granted(); }
    boolean canStart() { return !closed && !active() && link.canStart(); }
    boolean archiving() { return archiving; }
    boolean hasViewer() { return connected() && host.hasViewer(); }
    boolean takeViewerRequest() {
        if (!showOnResume) return false;
        showOnResume=false;
        return hasViewer();
    }
    Intent viewerIntent() { return host.viewerIntent(); }
    String summary() {
        if (link==CapsuleConnection.NONE) return status;
        if (link==CapsuleConnection.REQUESTING) return getString(R.string.capsule_connecting);
        var grant=host.grant();
        var labels=new java.util.ArrayList<String>();
        if (grant.graphicsProtocol()!=null) labels.add("x11".equals(grant.graphicsProtocol()) ? "X11" : "Wayland");
        if (host.hasAudio()) labels.add(getString(R.string.capsule_audio));
        if (grant.windows()) labels.add(getString(R.string.capsule_windows));
        if (grant.internet()) labels.add(getString(R.string.capsule_web));
        if (grant.automation()) labels.add("MCP");
        String services=String.join(", ",labels);
        String detail=getString(link==CapsuleConnection.ATTACHED ? R.string.capsule_connected : R.string.capsule_next,services);
        return status.isEmpty() ? detail : status+"\n"+detail;
    }
    boolean canConnectHost() { return !closed && linux() && host==null &&
            (!active() || terminal!=null) && initialized(); }
    boolean awaitingTerminalChoice() { return link==CapsuleConnection.OFFERED; }
    boolean canDefer() { return awaitingTerminalChoice() && !host.grant().scoped() && !host.launch.graphical(); }
    void defer() {
        if (!canDefer()) return;
        link=CapsuleConnection.NEXT;
        notifyChanged();
    }
    void confirmTerminalReplacement() {
        if (!awaitingTerminalChoice()) return;
        link=CapsuleConnection.REPLACING;
        endTerminal();
    }
    @Override public TerminalEmulator emulator() { return emulator; }
    @Override public Object inputIdentity() {
        return terminal != null && !closed && operation != null && !operation.isClosed() ? terminal : null;
    }

    private ProcessBuilder command(String... arguments) throws IOException {
        return LocalLinuxCommand.capsule(this).command(arguments);
    }
    private ProcessBuilder environment(ProcessBuilder builder) throws IOException {
        return LocalLinuxCommand.capsule(this).environment(builder);
    }

    enum Archive { IMPORT, BACKUP, TRANSFER, RESTORE }
    boolean canArchive(Archive action) {
        if (!canStart()) return false;
        return switch (action) {
            case IMPORT -> linux() && !initialized();
            case RESTORE -> !initialized();
            case BACKUP -> linux() && initialized();
            case TRANSFER -> initialized();
        };
    }
    void archive(Uri uri,Archive action) {
        boolean restore=action==Archive.IMPORT || action==Archive.RESTORE;
        if (!canArchive(action)) return;
        opened=true;
        archiving=true;
        var resources=new OperationResources(); operation=resources;
        var owner=lifetime.reserve(); owner.attach(resources);
        status=restore ? getString(R.string.capsule_restoring) : action==Archive.TRANSFER ? getString(R.string.capsule_exporting) : getString(R.string.capsule_backing_up);
        notifyChanged();
        work.execute(() -> {
            Exception failure=null;
            try {
                if (action==Archive.RESTORE) {
                    var manifest=new CapsuleFolder(getContentResolver(),uri).read(getCacheDir().toPath(),paths(),
                            getPackageName(),type,this::command,resources);
                    manifest.apply(this);
                } else if (action==Archive.IMPORT) EnvironmentArchives.restore(getCacheDir().toPath(),store(),
                        () -> getContentResolver().openInputStream(uri),this::command,resources);
                else if (action==Archive.TRANSFER) new CapsuleFolder(getContentResolver(),uri).write(
                        getApplicationInfo().loadLabel(getPackageManager()).toString(),getCacheDir().toPath(),paths(),
                        Path.of(getApplicationInfo().sourceDir),CapsuleManifest.capture(this,type),
                        this::command,resources);
                else EnvironmentArchives.backup(getCacheDir().toPath(),store(),
                        () -> getContentResolver().openOutputStream(uri,"wt"),this::command,resources);
            } catch (Exception error) {
                failure=error;
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            }
            Exception error=failure;
            main.post(() -> {
                // Complete on the same thread that accepts cancellation, before releasing its token.
                boolean cancelled=resources.isClosed();
                owner.close(); operation=null; archiving=false;
                status=cancelled ? getString(R.string.capsule_cancelled) : error!=null ? error.toString() :
                        action==Archive.RESTORE ? getString(R.string.capsule_restored) : restore ? "" :
                        action==Archive.TRANSFER ? getString(R.string.capsule_exported) : getString(R.string.capsule_saved);
                notifyChanged();
                if (action==Archive.IMPORT && !cancelled && error==null && !closed) startTerminal(CapsuleProfile.LINUX);
            });
        });
    }

    private io.github.mekhontsev.magicdesk.ExecutorSocketEndpoint.Factory endpoints() {
        return (name,uid,timeout,receiver) -> new io.github.mekhontsev.magicdesk.UnixSocketEndpoint(
                name,uid,timeout,receiver,getCacheDir().toPath());
    }

    private ProcessBuilder linuxTerminal(int rows,int columns,HostConnection.Grant grant,CapsuleLaunch launch,
            OperationResources resources) throws Exception {
        var options=EnvironmentCommand.settings(this).defaults();
        String nativeDir=getApplicationInfo().nativeLibraryDir;
        var bindings=new java.util.ArrayList<>(grant.arguments());
        bindings.addAll(io.github.mekhontsev.magicdesk.documents.PhoneStorage.capsule(this)
                .phoneStorage().arguments(this));
        var attachments=new io.github.mekhontsev.magicdesk.GuestAttachments(this,
                io.github.mekhontsev.magicdesk.documents.FolderMounts.INDEPENDENT, android.os.Process.myUid(),endpoints());
        resources.reserve().attach(attachments);
        bindings.addAll(attachments.arguments());
        var video = io.github.mekhontsev.magicdesk.VideoDecoding.enabled(this)
                ? io.github.mekhontsev.magicdesk.VideoProvider.local() : null;
        if (video != null) {
            resources.reserve().attach(video);
            bindings.addAll(java.util.List.of("--render-provider", video.name()));
        }
        var profile=io.github.mekhontsev.magicdesk.StandaloneNetwork.read(this);
        if (grant.internet() && profile.mode()!=io.github.mekhontsev.magicdesk.GuestNetworkProfile.Mode.NONE)
            throw new IOException("Temporary web access requires the private network profile. Reconnect using the new settings.");
        if (options.boot() && profile.mode()==io.github.mekhontsev.magicdesk.GuestNetworkProfile.Mode.HOST)
            bindings.addAll(java.util.List.of("--network", "bridge"));
        else bindings.addAll(profile.arguments());
        if (grant.scoped() || launch.graphical()) {
            bindings.addAll(java.util.List.of("--bind-ro-create",nativeDir,
                    io.github.mekhontsev.magicdesk.LinuxConnectionContract.HELPERS));
        }
        String startup=EnvironmentCommand.terminal(nativeDir+"/libshroot_cli.so",store().toString(),bindings,
                options, EnvironmentCommand.login(grant, options.boot(), launch));
        return environment(new ProcessBuilder(nativeDir+"/libmagicdesk_pty_bridge.so",
                Integer.toString(rows),Integer.toString(columns),getDataDir().toString(),
                nativeDir+"/libmagicdesk_mksh.so",startup));
    }

    void startTerminal(CapsuleProfile selected) {
        if (!canStart() || !selected.canStart(type,linux() && initialized(),link)) return;
        opened=true;
        int rows=emulator.mRows, columns=emulator.mColumns;
        var grant=host==null ? HostConnection.Grant.NONE : host.grant();
        var launch=host==null ? CapsuleLaunch.TERMINAL : host.launch;
        if (host!=null) {
            if (grant==HostConnection.Grant.NONE) { disconnectHost(); return; }
            link=CapsuleConnection.ATTACHED;
        }
        running=selected;
        var resources=new OperationResources(); operation=resources;
        var owner=lifetime.reserve();
        owner.attach(resources);
        status=getString(R.string.capsule_starting); notifyChanged();
        work.execute(() -> {
            NativePtyProcess pty=null;
            Exception failure=null;
            try {
                ProcessBuilder command=selected==CapsuleProfile.LINUX
                        ? linuxTerminal(rows,columns,grant,launch,resources)
                        : NativeShell.capsule(paths(),getApplicationInfo().nativeLibraryDir,rows,columns,selected==CapsuleProfile.FULL);
                pty=new NativePtyProcess(command,resources);
                if (resources.isClosed()) { pty.close(); return; }
                NativePtyProcess ready=pty;
                main.post(() -> {
                    if (operation==resources && !resources.isClosed() && !closed) {
                        terminal=ready;
                        showOnResume=launch.graphical() && hasViewer();
                        status=""; resizeTerminal(); notifyChanged();
                    }
                });
                byte[] buffer=new byte[32768]; int n;
                while ((n=pty.inputStream().read(buffer))>=0) deliverOutput(buffer,n);
            } catch (Exception error) {
                failure=error;
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            } finally {
                Exception error=failure;
                boolean cancelled=resources.isClosed();
                owner.close();
                main.post(() -> {
                    terminal=null; operation=null; running=null;
                    boolean restart=link==CapsuleConnection.REPLACING;
                    link=link.ended(grant.scoped() || launch.graphical());
                    if (link==CapsuleConnection.NONE && host!=null) disconnectHost();
                    if (!closed && restart && link==CapsuleConnection.NEXT) { startTerminal(CapsuleProfile.LINUX); return; }
                    status=cancelled || error==null ? getString(R.string.capsule_ended) : error.toString();
                    notifyChanged();
                });
            }
        });
    }
    private void deliverOutput(byte[] buffer,int count) throws IOException,InterruptedException {
        var delivered=new java.util.concurrent.CountDownLatch(1);
        if (!main.post(() -> {
            try {
                if (!closed) {
                    emulator.append(buffer,count);
                    if (observer!=null) observer.screenChanged();
                }
            } finally { delivered.countDown(); }
        })) throw new IOException("Terminal output handler stopped");
        // EVENT_WAIT: append consumes the borrowed buffer before the reader reuses it.
        // Service shutdown interrupts a pending delivery and terminates that reader.
        delivered.await();
    }
    boolean firstLaunch() {
        if (opened || !canStart() || !initialized()) return false;
        opened=true;
        return true;
    }
    private void writePty(byte[] data,int offset,int count) {
        NativePtyProcess pty=terminal;
        if (pty==null || closed) return;
        byte[] captured=java.util.Arrays.copyOfRange(data,offset,offset+count);
        input.execute(() -> { try { pty.write(captured); } catch (IOException error) {
            main.post(() -> {
                if (terminal==pty && operation!=null && !operation.isClosed() && !closed) {
                    status=error.toString(); notifyChanged();
                }
            });
        } });
    }
    void resize(int columns,int rows,int cellWidth,int cellHeight) {
        if (emulator.mColumns==columns && emulator.mRows==rows
                && emulator.getCellWidthPixels()==cellWidth && emulator.getCellHeightPixels()==cellHeight) return;
        emulator.resize(columns,rows,cellWidth,cellHeight);
        resizeTerminal();
        notifyChanged();
    }
    private void resizeTerminal() {
        NativePtyProcess pty=terminal;
        int rows=emulator.mRows, columns=emulator.mColumns;
        if (pty!=null && !closed) input.execute(() -> { try { pty.resize(rows,columns); } catch (IOException ignored) { } });
    }
    void endTerminal() {
        if (operation!=null) operation.close();
    }
    Intent connectHost(CapsuleLaunch launch) throws Exception {
        if (!canConnectHost()) throw new IOException("Linux is not ready for a connection");
        long generation=hostGeneration;
        host=new HostConnection(this,hostPackage,launch,() -> main.post(() -> {
            if (generation==hostGeneration) {
                if (link==CapsuleConnection.REQUESTING) cancelConnection();
                else { disconnectHost(); notifyChanged(); }
            }
        }));
        link=CapsuleConnection.REQUESTING;
        hostOwner=lifetime.reserve(); hostOwner.attach(host);
        return host.request(io.github.mekhontsev.magicdesk.StandaloneNetwork.read(this).mode()
                ==io.github.mekhontsev.magicdesk.GuestNetworkProfile.Mode.NONE);
    }
    void acceptHost(Intent reply) {
        HostConnection pending=host;
        if (pending==null || closed || link!=CapsuleConnection.REQUESTING) return;
        new Thread(() -> {
            try {
                pending.accept(reply);
                main.post(() -> {
                    if (pending!=host || closed) return;
                    link=link.accepted(active());
                    if (link==CapsuleConnection.NEXT) startTerminal(CapsuleProfile.LINUX);
                    else notifyChanged();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (pending==host) { cancelConnection(); status=error.toString(); notifyChanged(); }
                });
            }
        },"LinuxHostConnection").start();
    }
    void cancelConnection() {
        boolean fallback=host!=null && host.launch.graphical();
        disconnectHost();
        if (fallback) startTerminal(CapsuleProfile.LINUX);
        notifyChanged();
    }
    void disconnectHost() {
        hostGeneration++; host=null; link=CapsuleConnection.NONE; showOnResume=false;
        if (hostOwner!=null) { hostOwner.close(); hostOwner=null; }
    }
    private void notifyChanged() { if (observer!=null) observer.stateChanged(); }
    private void shutdown() {
        if (closed) return;
        closed=true; lifetime.close();
        work.shutdownNow(); input.shutdownNow();
        notifyChanged(); observer=null;
    }
    @Override public void onDestroy() { shutdown(); super.onDestroy(); }
}
