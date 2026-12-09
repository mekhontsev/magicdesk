package io.github.mekhontsev.magicdesk;

import android.os.SystemClock;

import java.util.concurrent.atomic.AtomicLong;

/** Named non-polling delays used by protocols, retries, and input gestures. */
public final class RuntimeDelays {
    private static final AtomicLong DELAYS = new AtomicLong();
    private static volatile String sLastReason = "none";
    public enum Reason {
        INPUT_GESTURE,
        SUPERVISOR_BACKOFF,
        VENDOR_COMMAND_SETTLE,
        WATCHDOG_TICK,
        STREAM_HEARTBEAT,
        WORKING_STATE_REFRESH,
        /** Android drops an application's notification updates above its enqueue rate. */
        NOTIFICATION_PACING,
        /** A Linux notification's own expiry timeout. */
        NOTIFICATION_EXPIRY
    }

    private RuntimeDelays() {
    }

    public static void schedule(android.os.Handler handler, Runnable action, Reason reason, long delayMillis) {
        validate(reason, delayMillis);
        record(reason);
        handler.postDelayed(action, delayMillis);
    }

    public static void pause(final Reason reason, final long delayMillis) {
        validate(reason, delayMillis);
        record(reason);
        SystemClock.sleep(delayMillis);
    }

    public static void pauseInterruptibly(
            final Reason reason,
            final long delayMillis) throws InterruptedException {
        validate(reason, delayMillis);
        record(reason);
        Thread.sleep(delayMillis);
    }

    static String diagnostics() {
        return "delays=" + DELAYS.get() + ", lastReason=" + sLastReason;
    }

    private static void validate(
            final Reason reason,
            final long delayMillis) {
        if (reason == null || delayMillis < 0L) {
            throw new IllegalArgumentException("invalid runtime delay");
        }
    }

    private static void record(final Reason reason) {
        DELAYS.incrementAndGet();
        sLastReason = reason.name();
    }
}
