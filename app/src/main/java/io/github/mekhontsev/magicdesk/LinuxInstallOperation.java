package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * One graphical Linux installation. The process owns it, not the wizard, so closing the window keeps
 * the installer running in its selected executor. Only one installation runs at a time.
 */
final class LinuxInstallOperation {
    enum State { RUNNING, COMPLETED, FAILED, CANCELLED }
    interface Listener { void changed(LinuxInstallOperation operation); }

    static final int LOG_LIMIT_CHARS = 256 * 1024;
    private static final int LINE_LIMIT_BYTES = 16 * 1024;
    private static LinuxInstallOperation sCurrent;

    final DesktopExecBackend backend;
    final String name;
    final List<String> arguments;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> mListeners = new CopyOnWriteArrayList<>();
    private final ByteArrayOutputStream mLine = new ByteArrayOutputStream();
    private final StringBuilder mLog = new StringBuilder();
    private final List<String> mStages = new ArrayList<>();
    private ShellCommandSession mSession;
    private State mState = State.RUNNING;
    private String mFailedStage = "";
    private boolean mRetained;
    private boolean mCancelRequested;
    private int mExitCode = -1;
    private String mError = "";
    private boolean mNotifyPosted;
    private long[] mDownload;

    private LinuxInstallOperation(DesktopExecBackend backend, String name, List<String> arguments) {
        this.backend = backend;
        this.name = name;
        this.arguments = List.copyOf(arguments);
    }

    static synchronized LinuxInstallOperation current() { return sCurrent; }

    /** Starts the bundled recipe; the previous finished operation, if any, is replaced. */
    static synchronized LinuxInstallOperation start(CommandExecution execution, String name, List<String> arguments) {
        if (sCurrent != null && sCurrent.state() == State.RUNNING) {
            throw new IllegalStateException("A Linux installation is already running");
        }
        if (execution.backend == DesktopExecBackend.TERMUX) throw new IllegalArgumentException("Shroot requires User or Shell");
        final var operation = new LinuxInstallOperation(execution.backend, name, arguments);
        final ShellCommandSession session = execution.session("");
        synchronized (operation) { operation.mSession = session; }
        sCurrent = operation;
        final Thread worker = new Thread(() -> operation.run(execution, session), "MagicDeskLinuxInstall");
        worker.start();
        return operation;
    }

    /** Extracts the APK's recipe into the executor's own temporary directory, then runs it unattended. */
    static String command(List<String> arguments) {
        final StringBuilder run = new StringBuilder("sh \"$f\" --yes --events");
        for (String argument : arguments) run.append(' ').append(ShellCommandLine.quote(argument));
        return "f=\"${TMPDIR:?}/magicdesk-install-linux-$$.sh\"; "
                + "unzip -p \"${" + CommandShellEnvironment.APK_ENV + ":?Open MagicDesk again}\" "
                + ShellCommandLine.quote("assets/" + LinuxInstallCatalog.ASSET) + " > \"$f\" || exit 70; "
                + run + "; s=$?; rm -f \"$f\"; exit $s";
    }

    private void run(CommandExecution execution, ShellCommandSession session) {
        int exitCode = -1;
        String error = "";
        try {
            execution.requireCurrent();
            final String shell = AndroidShell.path(MagicDeskApplication.applicationContext());
            exitCode = session.execute(ShellCommandLine.quote(shell) + " -c "
                    + ShellCommandLine.quote(command(arguments)) + " 2>&1 </dev/null", this::append).exitCode();
        } catch (Exception failure) {
            error = ShellAccess.usefulMessage(failure);
        } finally {
            session.close();
        }
        synchronized (this) {
            flushLine();
            mExitCode = exitCode;
            mError = error;
            if (mCancelRequested) mState = State.CANCELLED;
            else if (exitCode == 0 && error.isEmpty()) mState = State.COMPLETED;
            else mState = State.FAILED;
        }
        notifyListeners();
    }

    private synchronized void append(byte[] bytes, int offset, int length) {
        for (int i = offset; i < offset + length; i++) {
            if (bytes[i] == '\n') flushLine();
            else if (mLine.size() < LINE_LIMIT_BYTES) mLine.write(bytes[i]);
        }
        notifyListeners();
    }

    /** Lines are decoded whole, so UTF-8 sequences split between reads stay intact. */
    private void flushLine() {
        if (mLine.size() == 0) return;
        final String line = mLine.toString(StandardCharsets.UTF_8).replace("\r", "");
        mLine.reset();
        final Event event = Event.parse(line);
        final long[] download = downloadProgress(line);
        if (download != null) mDownload = download;
        if (event == null) {
            mLog.append(line).append('\n');
            if (mLog.length() > LOG_LIMIT_CHARS) {
                int cut = mLog.indexOf("\n", mLog.length() - LOG_LIMIT_CHARS);
                mLog.delete(0, cut < 0 ? mLog.length() - LOG_LIMIT_CHARS : cut + 1);
            }
        } else if (event.stage() != null) {
            if (!mStages.contains(event.stage())) mStages.add(event.stage());
        } else if (!event.ok()) {
            mFailedStage = event.failedStage();
            mRetained = event.retained();
        }
    }

    /** "Downloaded N / TOTAL bytes" from magicdesk download, as {N, TOTAL}. */
    static long[] downloadProgress(String line) {
        final var match = java.util.regex.Pattern.compile("Downloaded (\\d{1,18}) / (\\d{1,18}) bytes").matcher(line);
        if (!match.matches()) return null;
        final long done = Long.parseLong(match.group(1)), total = Long.parseLong(match.group(2));
        return total > 0 && done <= total ? new long[] {done, total} : null;
    }

    record Event(String stage, boolean ok, String failedStage, boolean retained) {
        static Event parse(String line) {
            if (!line.startsWith("@@magicdesk ")) return null;
            final String[] words = line.split(" ");
            if (words.length == 3 && words[1].equals("stage") && words[2].matches("[a-z-]+")) {
                return new Event(words[2], false, "", false);
            }
            if (words.length >= 3 && words[1].equals("result")) {
                if (words[2].equals("ok")) return new Event(null, true, "", true);
                String stage = "";
                boolean retained = false;
                for (int i = 3; i < words.length; i++) {
                    if (words[i].startsWith("stage=")) stage = words[i].substring(6);
                    if (words[i].equals("retained=yes")) retained = true;
                }
                return new Event(null, false, stage, retained);
            }
            return null;
        }
    }

    void cancel() {
        final ShellCommandSession session;
        synchronized (this) {
            if (mState != State.RUNNING) return;
            mCancelRequested = true;
            session = mSession;
        }
        if (session != null) session.close();
        notifyListeners();
    }

    void addListener(Listener listener) { mListeners.add(listener); }
    void removeListener(Listener listener) { mListeners.remove(listener); }

    /** Coalesces output bursts into one main-thread update. */
    private void notifyListeners() {
        synchronized (this) {
            if (mNotifyPosted) return;
            mNotifyPosted = true;
        }
        mMain.post(() -> {
            synchronized (this) { mNotifyPosted = false; }
            for (Listener listener : mListeners) listener.changed(this);
        });
    }

    synchronized State state() { return mState; }
    synchronized List<String> stages() { return List.copyOf(mStages); }
    synchronized String currentStage() { return mStages.isEmpty() ? "" : mStages.get(mStages.size() - 1); }
    synchronized String failedStage() { return mFailedStage; }
    synchronized boolean retained() { return mRetained; }
    synchronized boolean cancelRequested() { return mCancelRequested; }
    synchronized int exitCode() { return mExitCode; }
    synchronized String error() { return mError; }
    synchronized String log() { return mLog.toString(); }
    synchronized long[] download() { return mDownload == null ? null : mDownload.clone(); }
}
