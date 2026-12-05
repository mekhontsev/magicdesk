package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.IOException;
import java.lang.ref.WeakReference;

/** Lifecycle barrier for diagnostics acting as the non-phone test input guard. */
final class DesktopSelfTestGuardWindow {
    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<DiagnosticsActivity> sActivity = new WeakReference<>(null);
    private static Request sRequest = new Request(0);
    private static long sVisibleRunId;

    private static final class Request {
        final long runId;
        String failure = "";
        Request(long runId) { this.runId = runId; }
    }

    private DesktopSelfTestGuardWindow() { }

    static boolean accepts(final long runId) {
        synchronized (LOCK) {
            return runId > 0L && sRequest.runId == runId
                    && DesktopSelfTestRunState.isActive(runId);
        }
    }

    static void showAndWait(final Context context, final long runId,
            final long timeoutMillis) throws IOException {
        final Request request;
        synchronized (LOCK) {
            if (!DesktopSelfTestRunState.isActive(runId)) throw new IOException("inactive phone guard run");
            if (sRequest.runId == runId && sVisibleRunId == runId && sActivity.get() != null) return;
            request = replaceRequest(runId);
        }
        MAIN.post(() -> {
            synchronized (LOCK) {
                if (request != sRequest) return;
            }
            if (!accepts(runId)) {
                fail(request, "inactive phone guard run");
                return;
            }
            try {
                DiagnosticsActivity.showGuard(context, runId);
            } catch (RuntimeException error) {
                fail(request, DesktopSelfTestSteps.usefulMessage(error));
            }
        });
        awaitVisibility(request, timeoutMillis);
    }

    static boolean hideAndWait(final long timeoutMillis) {
        final Request request;
        final DiagnosticsActivity activity;
        synchronized (LOCK) {
            request = replaceRequest(0);
            activity = sActivity.get();
            if (activity == null) {
                sVisibleRunId = 0L;
                return true;
            }
        }
        MAIN.post(() -> {
            synchronized (LOCK) {
                if (sRequest != request || sActivity.get() != activity) return;
            }
            activity.releaseSelfTestGuard();
        });
        try {
            awaitVisibility(request, timeoutMillis);
            return true;
        } catch (IOException error) {
            return false;
        }
    }

    static boolean isVisible() {
        synchronized (LOCK) {
            return sVisibleRunId != 0 && sActivity.get() != null;
        }
    }

    private static Request replaceRequest(long runId) {
        sRequest = new Request(runId);
        LOCK.notifyAll();
        return sRequest;
    }

    static void resumed(final DiagnosticsActivity activity, final long runId) {
        synchronized (LOCK) {
            if (!accepts(runId)) {
                return;
            }
            sActivity = new WeakReference<>(activity);
            sVisibleRunId = runId;
            LOCK.notifyAll();
        }
        DesktopSelfTestPhoneInputGuard.noteWindowShown();
    }

    static void stopped(final DiagnosticsActivity activity, final boolean recreating) {
        final boolean wasVisible;
        synchronized (LOCK) {
            wasVisible = sActivity.get() == activity && sVisibleRunId != 0;
            if (sActivity.get() == activity) {
                sVisibleRunId = 0;
                LOCK.notifyAll();
            }
        }
        if (wasVisible && !recreating) {
            DesktopSelfTestPhoneInputGuard.noteWindowHidden();
        }
    }

    static void destroyed(final DiagnosticsActivity activity) {
        stopped(activity, activity.isChangingConfigurations());
        synchronized (LOCK) {
            if (sActivity.get() == activity) {
                sActivity.clear();
                LOCK.notifyAll();
            }
        }
    }

    private static void fail(final Request request, final String detail) {
        synchronized (LOCK) {
            if (request != sRequest) return;
            request.failure = detail;
            LOCK.notifyAll();
        }
    }

    private static void awaitVisibility(final Request request, final long timeoutMillis) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + timeoutMillis;
        synchronized (LOCK) {
            // EVENT_WAIT: matching Diagnostics lifecycle; expiry never acknowledges visibility.
            while (request == sRequest && request.failure.isEmpty()
                    && sVisibleRunId != request.runId) {
                final long remaining = deadline - SystemClock.uptimeMillis();
                if (remaining <= 0L) {
                    throw new IOException(request.runId != 0 ? "diagnostics resume timed out"
                            : "diagnostics guard hide timed out");
                }
                try {
                    EventDrivenWaits.await(LOCK,
                            EventDrivenWaits.Reason.SELF_TEST_GUARD_WINDOW, remaining);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException("diagnostics guard wait interrupted", error);
                }
            }
            if (request != sRequest) throw new IOException("phone guard request superseded");
            if (!request.failure.isEmpty()) throw new IOException(request.failure);
        }
    }
}
