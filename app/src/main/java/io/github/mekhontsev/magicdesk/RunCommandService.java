package io.github.mekhontsev.magicdesk;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.io.Closeable;
import java.io.IOException;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Android permission-gated adapter. No MCP grants, Desktop ownership, or implicit privilege startup. */
public final class RunCommandService extends Service {
    private static final String CHANNEL = "external_commands";
    private static final int NOTIFICATION = 17042;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final ExecutorService cleanup = Executors.newSingleThreadExecutor();
    private final HashMap<String, Job> jobs = new HashMap<>();
    private int lastStart;
    private boolean destroyed;

    @Override public void onCreate() {
        super.onCreate();
        var manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                getString(R.string.run_command_title), NotificationManager.IMPORTANCE_LOW));
    }

    private void foreground() {
        startForeground(NOTIFICATION, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_file_console).setContentTitle(getString(R.string.run_command_title))
                .setOngoing(true).build());
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        foreground();
        lastStart = startId;
        PendingIntent callback = null;
        String id = UUID.randomUUID().toString();
        try {
            if (intent == null || !(getPackageName() + ".RUN_COMMAND").equals(intent.getAction()))
                throw new IllegalArgumentException("Unknown command action");
            PendingIntent requested = TypedExtras.get(intent, "result", PendingIntent.class);
            // Android 11 does not expose mutability. An immutable token ignores the fill-in result.
            if (intent.hasExtra("result") && (requested == null
                    || android.os.Build.VERSION.SDK_INT >= 31 && requested.isImmutable()))
                throw new IllegalArgumentException("Result must be a mutable PendingIntent");
            callback = requested;
            if (!RunCommandPreferences.enabled(this)) throw new SecurityException("External commands are disabled");
            if (jobs.size() >= 4) throw new IllegalStateException("Too many active external commands");
            var request = RunCommandRequest.parse(intent.getStringExtra("request"));
            Job job = new Job(id, callback, request);
            jobs.put(id, job);
            // EVENT_WAIT: command exit or window handoff; expiry cancels this request's unhanded resources.
            main.postDelayed(job.timeout, request.timeoutMillis());
            try { workers.execute(job::start); }
            catch (RuntimeException error) { job.finish("failed", null, error); }
        } catch (Exception error) {
            deliver(callback, id, "failed", null, null, error);
            idle();
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        destroyed = true;
        for (var job : java.util.List.copyOf(jobs.values())) job.finish("cancelled", null, new IOException("Command service stopped"));
        workers.shutdown();
        cleanup.shutdown();
        super.onDestroy();
    }

    private void idle() {
        if (!destroyed && jobs.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelfResult(lastStart); }
    }

    private final class Job {
        final String id;
        final PendingIntent callback;
        final RunCommandRequest request;
        final CancellationSignal cancellation = new CancellationSignal();
        final BoundedText output = new BoundedText();
        final Runnable timeout = () -> finish("timed_out", null, new IOException("Command request timed out"));
        private Closeable execution;
        private boolean done;

        Job(String id, PendingIntent callback, RunCommandRequest request) {
            this.id = id; this.callback = callback; this.request = request;
        }
        synchronized boolean active() { return !done && !cancellation.isCanceled(); }
        void start() {
            try {
                if (!active()) return;
                var plan = new RunCommandLaunch(RunCommandService.this, request, cancellation);
                synchronized (this) { if (done) return; }
                if (request.mode().equals("background")) {
                    Closeable handle = plan.executor.start(plan.command, plan.directory, request.stdin(), output::write,
                            (result, error) -> main.post(() -> finish(error == null ? "exited" : "failed", result, error)));
                    synchronized (this) { if (!done) { execution = handle; return; } }
                    handle.close();
                } else {
                    var target = DesktopRuntimeBridge.resolveToolTarget("auto", request.displayId());
                    var display = DesktopDisplayCatalog.require(target.displayId, null);
                    main.post(() -> {
                        if (!active()) return;
                        try {
                            ApplicationEntryLauncher.launch(RunCommandService.this,
                                    ApplicationEntryLauncher.present(plan.request(), target, DesktopLaunchPresentation.automatic()),
                                    target, display.uniqueId, cancellation, this::active,
                                    error -> finish(error == null ? "launched" : "failed", null, error));
                        } catch (RuntimeException error) { finish("failed", null, error); }
                    });
                }
            } catch (Exception error) { main.post(() -> finish("failed", null, error)); }
        }
        void finish(String status, ShellCommandOutput.Result result, Throwable error) {
            final Closeable handle;
            synchronized (this) {
                if (done) return;
                done = true; handle = execution; execution = null;
            }
            main.removeCallbacks(timeout);
            // Closing a shell relay may wait for its process. Never hold the Android UI thread there.
            cleanup.execute(() -> {
                Throwable outcome = releaseExecution(status.equals("launched") ? null : cancellation::cancel, handle, error);
                main.post(() -> {
                    jobs.remove(id);
                    try { deliver(callback, id, error == null && outcome != null ? "failed" : status, result, output, outcome); }
                    finally { idle(); }
                });
            });
        }
    }

    static Throwable releaseExecution(Runnable cancel, Closeable handle, Throwable error) {
        if (cancel != null) try { cancel.run(); }
        catch (RuntimeException failure) { error = ResourceCleanup.combine(error, failure); }
        if (handle != null) try { handle.close(); }
        catch (IOException | RuntimeException failure) { error = ResourceCleanup.combine(error, failure); }
        return error;
    }

    private void deliver(PendingIntent callback, String id, String status, ShellCommandOutput.Result result,
            BoundedText output, Throwable error) {
        if (callback == null) return;
        try {
            Captured stdout = output == null ? new Captured("", false) : output.snapshot();
            BoundedText stderr = new BoundedText();
            if (result != null) stderr.accept(result.stderr());
            else if (error instanceof ShellCommandOutput.Failure failure) stderr.accept(failure.stderr);
            Intent value = new Intent().putExtra("requestId", id).putExtra("status", status)
                    .putExtra("stdout", stdout.text()).putExtra("stderr", stderr.text())
                    .putExtra("stdoutTruncated", stdout.truncated())
                    .putExtra("stderrTruncated", stderr.truncated || result != null && result.stderrTruncated()
                            || error instanceof ShellCommandOutput.Failure failure && failure.stderrTruncated);
            if (result != null) value.putExtra("exitCode", result.exitCode());
            if (error != null) {
                BoundedText message = new BoundedText(); message.accept(error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
                value.putExtra("error", message.text());
            }
            callback.send(this, 0, value);
        } catch (PendingIntent.CanceledException | RuntimeException ignored) {
            // Lost result delivery never replays execution.
        }
    }

    record Captured(String text, boolean truncated) { }

    static final class BoundedText {
        final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        boolean truncated;
        synchronized void write(byte[] input, int offset, int count) {
            int accepted = Math.min(count, RunCommandRequest.MAX_OUTPUT_BYTES - bytes.size());
            bytes.write(input, offset, accepted); truncated |= accepted != count;
        }
        void accept(String text) {
            int remaining = RunCommandRequest.MAX_OUTPUT_BYTES - bytes.size();
            if (text.isEmpty()) return;
            if (remaining == 0) { truncated = true; return; }
            if (text.length() <= remaining / 3) {
                byte[] input = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                write(input, 0, input.length);
                return;
            }
            var buffer = java.nio.ByteBuffer.allocate(remaining);
            var encoder = java.nio.charset.StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE);
            var status = encoder.encode(java.nio.CharBuffer.wrap(text), buffer, true);
            write(buffer.array(), 0, buffer.position());
            truncated |= status.isOverflow();
        }
        synchronized Captured snapshot() { return new Captured(text(), truncated); }
        synchronized String text() { return ByteStreams.utf8(bytes); }
    }
}
