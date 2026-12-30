package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * One graphical Linux installation through ShrootKit's front-end contract. The process owns it, not
 * the wizard, so closing the window keeps the installer running in its selected executor. Only one
 * installation runs at a time.
 */
final class LinuxInstallOperation implements ShellCommandOutput.Sink {
    enum State { RUNNING, COMPLETED, FAILED, CANCELLED }
    interface Listener {
        void changed(LinuxInstallOperation operation);
        void logChanged(LinuxInstallOperation operation);
    }

    static final int LOG_LIMIT_CHARS = 256 * 1024;
    private static final int LINE_LIMIT_BYTES = 16 * 1024;
    private static LinuxInstallOperation sCurrent;

    final CommandExecution execution;
    private final android.content.Context mContext;
    /** Distribution and resolver are selected together, only when creating the image. */
    record Image(String distribution, String dns) { }

    record Request(String name, String defaultUser, List<String> setup, Image image) {
        Request {
            defaultUser = GuestSessionOptions.account(defaultUser);
            setup = List.copyOf(setup);
        }

        List<String> arguments() {
            var args = new ArrayList<>(List.of("--name", name));
            if (image == null) args.add("--resume");
            else args.addAll(List.of("--distro", image.distribution(), "--dns", image.dns()));
            args.addAll(setup);
            return args;
        }

        Request retry(Event result) {
            if (result == null || result.outcome() != Outcome.FAILED) return null;
            if (result.resume()) return new Request(name, defaultUser, setup, null);
            return result.retained() == Retained.NO ? this : null;
        }

        Request withDns(String dns) {
            return new Request(name, defaultUser, setup, new Image(image.distribution(), dns));
        }
    }

    final Request request;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> mListeners = new CopyOnWriteArrayList<>();
    private final ByteArrayOutputStream mLine = new ByteArrayOutputStream();
    private final ByteArrayOutputStream mLogLine = new ByteArrayOutputStream();
    private final StringBuilder mLog = new StringBuilder();
    private final List<String> mStages = new ArrayList<>();
    private Closeable mRun;
    private State mState = State.RUNNING;
    private Event mResult;
    private boolean mCancelRequested;
    private int mExitCode = -1;
    private String mError = "";
    private boolean mNotifyPosted;
    private boolean mProgressChanged;

    private LinuxInstallOperation(android.content.Context context, CommandExecution execution, Request request) {
        mContext = context.getApplicationContext();
        this.execution = execution;
        this.request = request;
    }

    static synchronized LinuxInstallOperation current() { return sCurrent; }

    /** Runs the executor's downloaded ShrootKit; the previous finished operation, if any, is replaced. */
    static synchronized LinuxInstallOperation start(android.content.Context context, CommandExecution execution,
            Request request) {
        if (sCurrent != null && sCurrent.state() == State.RUNNING) {
            throw new IllegalStateException("A Linux installation is already running");
        }
        if (execution.backend == DesktopExecBackend.TERMUX) throw new IllegalArgumentException("Shroot requires User or Shell");
        final var operation = new LinuxInstallOperation(context, execution, request);
        final String command = command(execution.shell(),
                LinuxInstallCatalog.installer(execution), request.arguments());
        final Closeable run = execution.start(command, "", null, operation,
                (result, error) -> operation.finish(result == null ? -1 : result.exitCode(),
                        error == null ? "" : ShellAccess.usefulMessage(error)));
        synchronized (operation) {
            if (operation.mState == State.RUNNING) operation.mRun = run;
            if (operation.mCancelRequested) closeQuietly(run);
        }
        sCurrent = operation;
        return operation;
    }

    static String command(String shell, String installer, List<String> arguments) {
        final StringBuilder run = new StringBuilder("exec ").append(ShellCommandLine.quote(shell)).append(' ')
                .append(ShellCommandLine.quote(installer)).append(" --events --yes");
        for (String argument : arguments) run.append(' ').append(ShellCommandLine.quote(argument));
        return run.toString();
    }

    private static void closeQuietly(Closeable closeable) {
        try { closeable.close(); } catch (IOException ignored) { }
    }

    private void finish(int exitCode, String error) {
        boolean select;
        synchronized (this) {
            // A cancellation and a completion that was already running can both arrive.
            if (mState != State.RUNNING) return;
            flushLine(mLine);
            flushLine(mLogLine);
            select = !request.defaultUser().isEmpty() && outcome(mCancelRequested, mResult, exitCode, error) == State.COMPLETED;
        }
        // Resolve the installed store, not its reusable name. No guest launch or shell on the UI thread.
        GuestSessionSettings settings = null;
        String warning = "";
        if (select) {
            try {
                var store = GuestEnvironment.absolute(GuestEnvironmentOperations.read(execution, "", "path", request.name()),
                        "environment store");
                settings = GuestLaunchSettings.sessions(mContext, execution, store);
            } catch (IOException | RuntimeException e) {
                warning = mContext.getString(R.string.guest_default_user_failed, ShellAccess.usefulMessage(e));
            }
        }
        synchronized (this) {
            if (mState != State.RUNNING) return;
            mExitCode = exitCode;
            mError = error;
            mState = outcome(mCancelRequested, mResult, exitCode, error);
            if (mState == State.COMPLETED) {
                if (settings != null) settings.selectUser(request.defaultUser());
                mError = warning;
            }
            mRun = null;
        }
        notifyListeners(true);
    }

    /** Success needs both {@code result ok} and status zero; a lost stream has no final record. */
    static State outcome(boolean cancelRequested, Event result, int exitCode, String error) {
        if (cancelRequested) return State.CANCELLED;
        if (result != null && result.outcome() == Outcome.OK && exitCode == 0 && error.isEmpty()) return State.COMPLETED;
        if (result != null && result.outcome() == Outcome.CANCELLED) return State.CANCELLED;
        return State.FAILED;
    }

    @Override public synchronized void write(byte[] bytes, int offset, int length) {
        append(mLine, bytes, offset, length);
    }

    @Override public synchronized void stderr(byte[] bytes, int offset, int length) {
        append(mLogLine, bytes, offset, length);
    }

    private void append(ByteArrayOutputStream buffer, byte[] bytes, int offset, int length) {
        if (mState != State.RUNNING) return;
        for (int i = offset; i < offset + length; i++) {
            if (bytes[i] == '\n') flushLine(buffer);
            else if (buffer.size() < LINE_LIMIT_BYTES) buffer.write(bytes[i]);
        }
    }

    private void flushLine(ByteArrayOutputStream buffer) {
        if (buffer.size() == 0) return;
        String line = ByteStreams.utf8(buffer);
        buffer.reset();
        final Event event = buffer == mLine ? Event.parse(line) : null;
        if (event == null) {
            // A progress meter redraws its line with carriage returns; keep what it shows last.
            final int redraw = line.lastIndexOf('\r', line.length() - 2);
            line = (redraw >= 0 ? line.substring(redraw + 1) : line).replace("\r", "");
            mLog.append(line).append('\n');
            if (mLog.length() > LOG_LIMIT_CHARS) {
                final int cut = mLog.indexOf("\n", mLog.length() - LOG_LIMIT_CHARS * 3 / 4);
                mLog.delete(0, cut < 0 ? mLog.length() - LOG_LIMIT_CHARS : cut + 1);
            }
        } else if (event.stage() != null) {
            if (!mStages.contains(event.stage())) mStages.add(event.stage());
            else { mStages.remove(event.stage()); mStages.add(event.stage()); }
        } else {
            mResult = event;
        }
        notifyListeners(event != null);
    }

    enum Outcome { OK, CANCELLED, FAILED }

    /** Whether ShrootKit retained an environment after a failure, as its result record states it. */
    enum Retained { YES, NO, UNKNOWN }

    /** One {@code @@shrootkit} record: a stage, or the final result. */
    record Event(String stage, Outcome outcome, String failedStage, int status, Retained retained, boolean resume) {
        static Event parse(String line) {
            if (!line.startsWith("@@shrootkit ")) return null;
            final String[] words = line.trim().split(" ");
            if (words.length == 3 && words[1].equals("stage") && words[2].matches("[a-z][a-z0-9-]{0,31}")) {
                return new Event(words[2], null, "", 0, Retained.UNKNOWN, false);
            }
            if (words.length < 3 || !words[1].equals("result")) return null;
            switch (words[2]) {
                case "ok": return new Event(null, Outcome.OK, "", 0, Retained.YES, false);
                case "cancelled": return new Event(null, Outcome.CANCELLED, "", 0, Retained.NO, false);
                case "failed": break;
                default: return null;
            }
            String stage = "";
            int status = -1;
            Retained retained = Retained.UNKNOWN;
            boolean resume = false;
            for (int i = 3; i < words.length; i++) {
                final String word = words[i];
                if (word.startsWith("stage=")) stage = word.substring(6);
                else if (word.matches("status=\\d{1,3}")) status = Integer.parseInt(word.substring(7));
                else if (word.equals("retained=yes")) retained = Retained.YES;
                else if (word.equals("retained=no")) retained = Retained.NO;
                else if (word.equals("resume=yes")) resume = true;
            }
            return new Event(null, Outcome.FAILED, stage, status, retained, resume);
        }
    }

    void cancel() {
        final Closeable run;
        synchronized (this) {
            if (mState != State.RUNNING) return;
            mCancelRequested = true;
            run = mRun;
        }
        if (run != null) closeQuietly(run);
        // Closing the run suppresses its completion; the operation ends here instead.
        finish(-1, "");
    }

    void addListener(Listener listener) { mListeners.add(listener); }
    void removeListener(Listener listener) { mListeners.remove(listener); }

    /** Coalesces output bursts into one main-thread update. */
    private void notifyListeners(boolean progress) {
        synchronized (this) {
            if (mListeners.isEmpty()) return;
            mProgressChanged |= progress;
            if (mNotifyPosted) return;
            mNotifyPosted = true;
        }
        mMain.post(() -> {
            final boolean update;
            synchronized (this) { update = mProgressChanged; mProgressChanged = false; mNotifyPosted = false; }
            for (Listener listener : mListeners) {
                if (update) listener.changed(this); else listener.logChanged(this);
            }
        });
    }

    synchronized State state() { return mState; }
    synchronized List<String> stages() { return List.copyOf(mStages); }
    synchronized String currentStage() { return mStages.isEmpty() ? "" : mStages.get(mStages.size() - 1); }
    synchronized String failedStage() { return mResult == null ? "" : mResult.failedStage(); }
    synchronized boolean hasResult() { return mResult != null; }
    synchronized Request retryRequest() {
        return mState == State.FAILED && !mCancelRequested ? request.retry(mResult) : null;
    }
    synchronized int exitCode() { return mExitCode; }
    synchronized String error() { return mError; }
    synchronized String log() { return mLog.toString(); }
}
