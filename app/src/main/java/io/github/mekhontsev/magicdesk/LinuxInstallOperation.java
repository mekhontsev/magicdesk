package io.github.mekhontsev.magicdesk;

import android.content.Context;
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
final class LinuxInstallOperation {
    enum State { RUNNING, COMPLETED, FAILED, CANCELLED }
    interface Listener { void changed(LinuxInstallOperation operation); }

    static final int LOG_LIMIT_CHARS = 256 * 1024;
    private static final int LINE_LIMIT_BYTES = 16 * 1024;
    /** Prefix that the wrapper adds to each line of ShrootKit's stderr, which carries the install log. */
    static final char LOG_PREFIX = '|';
    private static LinuxInstallOperation sCurrent;

    final DesktopExecBackend backend;
    final String name;
    final List<String> arguments;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> mListeners = new CopyOnWriteArrayList<>();
    private final ByteArrayOutputStream mLine = new ByteArrayOutputStream();
    private final StringBuilder mLog = new StringBuilder();
    private final List<String> mStages = new ArrayList<>();
    private Closeable mRun;
    private State mState = State.RUNNING;
    private Event mResult;
    private boolean mCancelRequested;
    private int mExitCode = -1;
    private String mError = "";
    private boolean mNotifyPosted;

    private LinuxInstallOperation(DesktopExecBackend backend, String name, List<String> arguments) {
        this.backend = backend;
        this.name = name;
        this.arguments = List.copyOf(arguments);
    }

    static synchronized LinuxInstallOperation current() { return sCurrent; }

    /** Runs the executor's downloaded ShrootKit; the previous finished operation, if any, is replaced. */
    static synchronized LinuxInstallOperation start(Context context, CommandExecution execution, String name,
            List<String> arguments) {
        if (sCurrent != null && sCurrent.state() == State.RUNNING) {
            throw new IllegalStateException("A Linux installation is already running");
        }
        if (execution.backend == DesktopExecBackend.TERMUX) throw new IllegalArgumentException("Shroot requires User or Shell");
        final var operation = new LinuxInstallOperation(execution.backend, name, arguments);
        final String command = command(LinuxInstallCatalog.curl(context), execution.shell(),
                LinuxInstallCatalog.installer(execution), arguments);
        sCurrent = operation;
        final Closeable run = execution.start(command, "", null, operation::append,
                (result, error) -> operation.finish(result == null ? -1 : result.exitCode(),
                        error == null ? "" : ShellAccess.usefulMessage(error)));
        synchronized (operation) {
            operation.mRun = run;
            if (operation.mCancelRequested) closeQuietly(run);
        }
        return operation;
    }

    /**
     * Runs ShrootKit unattended with {@code --events}. Its stdout carries only records; each line
     * of its stderr, the install log, is prefixed so that both reach the same ordered stream. The
     * command's status is ShrootKit's. A missing download is fetched again, as the console does.
     * The wrapper is POSIX shell, without {@code pipefail}.
     */
    static String command(String curl, String shell, String installer, List<String> arguments) {
        final StringBuilder run = new StringBuilder("run ").append(ShellCommandLine.quote(shell)).append(' ')
                .append(ShellCommandLine.quote(installer)).append(" --events --yes");
        for (String argument : arguments) run.append(' ').append(ShellCommandLine.quote(argument));
        return "exec 3>&1; "
                + "run() { status=$( { { \"$@\" 2>&1 >&3 3>&- 4>&-; echo $? >&4; } | "
                + "while IFS= read -r line || [ -n \"$line\" ]; do printf '" + LOG_PREFIX + "%s\\n' \"$line\"; done >&3; } 4>&1 ); "
                + "return \"$status\"; }; "
                + "[ -s " + ShellCommandLine.quote(installer) + " ] || run " + ShellCommandLine.quote(shell) + " -c "
                + ShellCommandLine.quote(LinuxInstallCatalog.downloadCommand(curl, installer)) + " || exit $?; "
                + run + "; exit $?";
    }

    private static void closeQuietly(Closeable closeable) {
        try { closeable.close(); } catch (IOException ignored) { }
    }

    private void finish(int exitCode, String error) {
        synchronized (this) {
            // A cancellation and a completion that was already running can both arrive.
            if (mState != State.RUNNING) return;
            flushLine();
            mExitCode = exitCode;
            mError = error;
            mState = outcome(mCancelRequested, mResult, exitCode, error);
        }
        notifyListeners();
    }

    /** Success needs both {@code result ok} and status zero; a lost stream has no final record. */
    static State outcome(boolean cancelRequested, Event result, int exitCode, String error) {
        if (cancelRequested) return State.CANCELLED;
        if (result != null && result.outcome() == Outcome.OK && exitCode == 0 && error.isEmpty()) return State.COMPLETED;
        if (result != null && result.outcome() == Outcome.CANCELLED) return State.CANCELLED;
        return State.FAILED;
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
        String line = mLine.toString(StandardCharsets.UTF_8);
        mLine.reset();
        final Event event = line.isEmpty() || line.charAt(0) == LOG_PREFIX ? null : Event.parse(line);
        if (event == null) {
            if (!line.isEmpty() && line.charAt(0) == LOG_PREFIX) line = line.substring(1);
            // A progress meter redraws its line with carriage returns; keep what it shows last.
            final int redraw = line.lastIndexOf('\r', line.length() - 2);
            line = (redraw >= 0 ? line.substring(redraw + 1) : line).replace("\r", "");
            mLog.append(line).append('\n');
            if (mLog.length() > LOG_LIMIT_CHARS) {
                final int cut = mLog.indexOf("\n", mLog.length() - LOG_LIMIT_CHARS);
                mLog.delete(0, cut < 0 ? mLog.length() - LOG_LIMIT_CHARS : cut + 1);
            }
        } else if (event.stage() != null) {
            if (!mStages.contains(event.stage())) mStages.add(event.stage());
            else { mStages.remove(event.stage()); mStages.add(event.stage()); }
        } else {
            mResult = event;
        }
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
    synchronized String failedStage() { return mResult == null ? "" : mResult.failedStage(); }
    synchronized Retained retained() { return mResult == null ? Retained.UNKNOWN : mResult.retained(); }
    /** ShrootKit offers {@code --resume} only for {@code resume=yes}, not merely because the environment exists. */
    synchronized boolean resumable() { return mResult != null && mResult.resume(); }
    synchronized boolean hasResult() { return mResult != null; }
    synchronized boolean cancelRequested() { return mCancelRequested; }
    synchronized int exitCode() { return mExitCode; }
    synchronized String error() { return mError; }
    synchronized String log() { return mLog.toString(); }
}
