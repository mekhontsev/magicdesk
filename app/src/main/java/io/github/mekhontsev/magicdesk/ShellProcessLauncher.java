package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** A private Binder handoff for a standalone privileged child. */
final class ShellProcessLauncher implements ShellServiceLauncher {
    private static final long START_TIMEOUT_MILLIS = 60_000;
    private static final long ADB_START_TIMEOUT_MILLIS = 120_000;
    private static final long WIRELESS_ADB_IO_TIMEOUT_MILLIS = 30_000;
    private static final ConcurrentHashMap<String, Pending> PENDING = new ConcurrentHashMap<>();
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ShellBackend mBackend;
    private final int mUid;
    private volatile ShellAccess.Snapshot mSnapshot;
    private volatile boolean mMayStart;
    private volatile Pending mAdbPending;
    private Runnable mChanged;

    ShellProcessLauncher(ShellBackend backend) {
        mBackend = backend;
        mUid = RuntimeLimits.active().targetUid(backend == ShellBackend.ADB ? 2000 : 0);
        mMayStart = backend != ShellBackend.ADB;
        mSnapshot = ShellAccess.Snapshot.unavailable(backend, true, backend == ShellBackend.ADB
                ? MagicDeskApplication.applicationContext().getString(R.string.setup_status_adb_waiting)
                : "Privileged process has not connected");
    }

    @Override public void initialize(Runnable changed, Runnable disconnected) { mChanged = changed; }
    @Override public ShellAccess.Snapshot inspect() { return mSnapshot; }
    @Override public boolean canBind() { return mMayStart; }
    @Override public long bindTimeoutMillis() {
        return mBackend == ShellBackend.ADB ? ADB_START_TIMEOUT_MILLIS : START_TIMEOUT_MILLIS;
    }

    @Override public Binding bind(Service service, String tag, ServiceConnection connection) {
        final Pending pending = new Pending(this, service, connection);
        if (service == Service.COMMAND) {
            mMayStart = false;
            mSnapshot = ShellAccess.Snapshot.unavailable(mBackend, true, switch (mBackend) {
                case ROOT -> "Connecting privileged service; approve MagicDesk in the root manager if requested";
                case SHIZUKU -> "Starting shell service through Shizuku";
                case ADB -> MagicDeskApplication.applicationContext().getString(R.string.setup_status_adb_waiting);
            });
        }
        PENDING.put(pending.token, pending);
        // This is the deadline for authorization and the one-shot Binder handoff, not a retry delay.
        mMain.postDelayed(pending.timeout, bindTimeoutMillis());
        if (mBackend == ShellBackend.ADB && service == Service.COMMAND) {
            mAdbPending = pending;
        } else {
            new Thread(() -> launch(pending), "MagicDeskServiceBootstrap").start();
        }
        return pending;
    }

    private void launch(Pending pending) {
        try {
            final Context context = MagicDeskApplication.applicationContext();
            final int userId = FrameworkUserApi.userId(android.os.Process.myUserHandle());
            if (mBackend == ShellBackend.SHIZUKU) {
                pending.confirmPid(ShizukuServiceLauncher.startRestrictedProcess(pending.service, pending.token, userId));
                return;
            }
            final String command = ShellServiceStartup.shellCommand(context,
                    pending.service, pending.token, userId, mUid);
            if (mBackend == ShellBackend.ADB) {
                pending.confirmPid(parsePid(ShellAccess.run(command)));
                return;
            }
            final var result = BoundedProcessRunner.run(new ProcessBuilder("su", "-c", "exec " + command)
                    .redirectErrorStream(true).start(), START_TIMEOUT_MILLIS, 8192);
            if (result.exitCode != 0) throw new IOException("su exited " + result.exitCode + ": " + result.output.trim());
            pending.confirmPid(parsePid(result.output));
        } catch (IOException | RuntimeException error) {
            mMain.post(() -> pending.fail(ShellAccess.usefulMessage(error)));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            mMain.post(() -> pending.fail("privileged startup interrupted"));
        }
    }

    static int parsePid(String output) throws IOException {
        int pid = -1;
        for (String line : output.split("\\R")) {
            if (!line.startsWith("MAGICDESK_PID=")) continue;
            try {
                if (pid != -1) throw new IOException("Bootstrap reported multiple PIDs");
                pid = Integer.parseInt(line.substring("MAGICDESK_PID=".length()));
                if (pid <= 0) throw new IOException("Bootstrap reported an invalid PID");
            } catch (NumberFormatException error) { throw new IOException("Bootstrap reported an invalid PID", error); }
        }
        if (pid == -1) throw new IOException("Bootstrap did not report the service PID");
        return pid;
    }

    static Bundle attach(String token, Bundle extras, int pid, int uid) {
        final Pending pending = token == null ? null : PENDING.get(token);
        if (pending == null || !BuildConfig.SOURCE_ID.equals(extras.getString("sourceId"))) {
            throw new SecurityException("unknown privileged startup or APK build");
        }
        if (pending.launcher.mUid != uid) throw new SecurityException("unexpected service UID");
        return pending.attach(extras.getBinder("service"), pid);
    }

    static void confirmAdbPid(String token, int pid, int uid) {
        final Pending pending = token == null ? null : PENDING.get(token);
        if (uid != 2000 || pending == null || pending.launcher.mBackend != ShellBackend.ADB
                || pending.service != Service.COMMAND) {
            throw new SecurityException("unknown ADB Shell startup");
        }
        pending.confirmPid(pid);
    }

    @Override public void requestPermission() {
        mMayStart = true;
        mChanged.run();
    }
    @Override public void openManager(Context context) {
        if (mBackend != ShellBackend.ADB) {
            requestPermission();
            return;
        }
        if (!(context instanceof Activity activity)) throw new IllegalArgumentException("ADB setup needs an Activity");
        if (RuntimeLimits.restartRequired(activity)) {
            throw new IllegalStateException(activity.getString(R.string.access_restart_required));
        }
        final boolean paired = WirelessAdbBootstrap.isPaired(activity);
        final CharSequence[] options = {
                activity.getString(paired ? R.string.setup_adb_start_wireless : R.string.setup_adb_pair),
                activity.getString(paired ? R.string.setup_adb_pair_again : R.string.setup_adb_start_computer)
        };
        final var dialog = UiDialogs.builder(activity).setTitle(R.string.setup_action_start_adb);
        dialog.setItems(options, (ignored, choice) -> {
            if (choice == 0 && paired) startWireless(activity);
            else if (choice == 0 || paired) {
                activity.startActivity(new Intent(activity, WirelessAdbPairingActivity.class));
            } else showComputerCommand(activity);
        });
        if (paired) dialog.setNeutralButton(R.string.setup_adb_start_computer,
                (ignored, which) -> showComputerCommand(activity));
        dialog.setNegativeButton(R.string.action_close, null).show();
    }

    private Pending prepareAdbRequest() {
        ShellAccess.requestPermission();
        final Pending pending = mAdbPending;
        return pending != null && PENDING.get(pending.token) == pending ? pending : null;
    }

    private String adbScript(Context context, Pending pending) {
        final int userId = FrameworkUserApi.userId(android.os.Process.myUserHandle());
        final String launcher = ShellServiceStartup.shellCommand(context, pending.service, pending.token, userId, mUid);
        return ShellServiceStartup.adbScript(launcher, ShellServiceProvider.AUTHORITY, pending.token, userId);
    }

    private void startWireless(Activity activity) {
        final Pending pending = prepareAdbRequest();
        if (pending == null || !pending.beginWireless()) return;
        final Context app = activity.getApplicationContext();
        final String script = adbScript(app, pending);
        Toast.makeText(activity, R.string.setup_adb_wireless_starting, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final var connection = new java.util.concurrent.atomic.AtomicReference<java.io.Closeable>();
            // EVENT_WAIT: the daemon's stream close ends the read; on timeout closing the connection
            // unblocks socket I/O and the attempt fails without affecting the pending handoff deadline.
            final Runnable deadline = () -> closeQuietly(connection.getAndSet(null));
            mMain.postDelayed(deadline, WIRELESS_ADB_IO_TIMEOUT_MILLIS);
            try {
                WirelessAdbBootstrap.start(app, script, connection::set);
            } catch (Exception | LinkageError error) {
                Log.w("MagicDeskWirelessAdb", "Startup failed", error);
                mMain.post(() -> wirelessFailed(activity, pending));
            } finally {
                mMain.removeCallbacks(deadline);
                connection.set(null);
            }
        }, "MagicDeskWirelessAdb").start();
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) return;
        try { closeable.close(); }
        catch (IOException error) { Log.w("MagicDeskWirelessAdb", "Could not close the ADB connection", error); }
    }

    private void wirelessFailed(Activity activity, Pending pending) {
        // A confirmed PID means the service started; only the transport's report was lost.
        if (PENDING.get(pending.token) != pending || pending.pidConfirmed()) return;
        pending.fail(activity.getString(R.string.setup_adb_wireless_failed));
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            UiDialogs.builder(activity).setMessage(R.string.setup_adb_wireless_failed)
                    .setPositiveButton(R.string.setup_adb_pair_again, (dialog, which) -> activity.startActivity(
                            new Intent(activity, WirelessAdbPairingActivity.class)))
                    .setNegativeButton(R.string.action_close, null).show();
        }
    }

    private void showComputerCommand(Activity activity) {
        final Pending pending = prepareAdbRequest();
        if (pending == null) return;
        final String command = ShellServiceStartup.adbCommand(adbScript(activity, pending));
        UiDialogs.builder(activity).setTitle(R.string.setup_action_start_adb)
                .setMessage(activity.getString(R.string.setup_adb_command, command))
                .setPositiveButton(R.string.console_copy_command, (dialog, which) -> {
                    final ClipData clip = ClipData.newPlainText("ADB Shell", command);
                    final PersistableBundle extras = new PersistableBundle();
                    extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                    clip.getDescription().setExtras(extras);
                    activity.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
                }).setNegativeButton(R.string.action_close, null).show();
    }

    private static final class Pending implements Binding {
        final String token = UUID.randomUUID().toString();
        final long deadline;
        final ShellProcessLauncher launcher;
        final Service service;
        final ServiceConnection connection;
        final Binder owner = new Binder();
        final Runnable timeout = () -> fail("Privilege authorization or Binder handoff timed out");
        final IBinder.DeathRecipient death;
        private IBinder mBinder;
        private boolean mClosed;
        private boolean mWirelessStarted;
        private int mExpectedPid;

        Pending(ShellProcessLauncher launcher, Service service, ServiceConnection connection) {
            this.launcher = launcher;
            this.service = service;
            this.connection = connection;
            deadline = SystemClock.uptimeMillis() + launcher.bindTimeoutMillis();
            death = () -> launcher.mMain.post(() -> fail("privileged service disconnected"));
        }

        synchronized boolean beginWireless() {
            if (mClosed || mWirelessStarted || mExpectedPid != 0 || SystemClock.uptimeMillis() >= deadline) return false;
            mWirelessStarted = true;
            return true;
        }

        synchronized boolean pidConfirmed() { return mExpectedPid != 0; }

        synchronized Bundle attach(IBinder binder, int pid) {
            // Wait for the process launcher to report its own child's PID independently of the handoff.
            while (!mClosed && mExpectedPid == 0) {
                final long remaining = deadline - SystemClock.uptimeMillis();
                if (remaining <= 0) break;
                try { EventDrivenWaits.await(this, EventDrivenWaits.Reason.SERVICE_BINDING, remaining); }
                catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("service PID confirmation interrupted", error);
                }
            }
            if (mClosed || mBinder != null || SystemClock.uptimeMillis() >= deadline || binder == null || pid <= 0) {
                throw new SecurityException("expired or invalid service handoff");
            }
            if (pid != mExpectedPid) throw new SecurityException("foreign service PID");
            try { binder.linkToDeath(death, 0); }
            catch (android.os.RemoteException error) { throw new IllegalStateException("privileged process died during handoff", error); }
            mBinder = binder;
            PENDING.remove(token, this);
            launcher.mMain.removeCallbacks(timeout);
            launcher.mMain.post(() -> {
                synchronized (this) {
                    if (mClosed) return;
                    if (service == Service.COMMAND) {
                        launcher.mMayStart = launcher.mBackend != ShellBackend.ADB;
                        launcher.mSnapshot = new ShellAccess.Snapshot(launcher.mBackend, true, true, true,
                                launcher.mUid, -1, "");
                    }
                }
                connection.onServiceConnected(component(), binder);
            });
            final Bundle response = new Bundle();
            response.putBinder("owner", owner);
            return response;
        }

        private ComponentName component() { return new ComponentName(BuildConfig.APPLICATION_ID, service.implementation.getName()); }

        synchronized void confirmPid(int pid) {
            if (pid <= 0 || mClosed || mExpectedPid != 0 || SystemClock.uptimeMillis() >= deadline) {
                throw new SecurityException("expired or invalid service PID confirmation");
            }
            mExpectedPid = pid;
            notifyAll();
        }

        void fail(String error) {
            synchronized (this) {
                if (mClosed) return;
                mClosed = true;
                PENDING.remove(token, this);
                launcher.mMain.removeCallbacks(timeout);
                notifyAll();
                if (service == Service.COMMAND) launcher.mSnapshot = ShellAccess.Snapshot.unavailable(launcher.mBackend, true, error);
            }
            Log.w("MagicDeskRoot", error);
            connection.onServiceDisconnected(component());
        }

        @Override public void close(boolean terminate) {
            final IBinder binder;
            synchronized (this) {
                mClosed = true;
                PENDING.remove(token, this);
                launcher.mMain.removeCallbacks(timeout);
                binder = mBinder;
                mBinder = null;
                notifyAll();
            }
            if (binder == null) return;
            binder.unlinkToDeath(death, 0);
            if (terminate) {
                try {
                    if (service == Service.COMMAND) IShellCommandService.Stub.asInterface(binder).destroy();
                    else IAppUpdateWorker.Stub.asInterface(binder).destroy();
                } catch (android.os.RemoteException ignored) { /* Process exit can precede the reply. */ }
            }
        }
    }
}
