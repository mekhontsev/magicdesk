package io.github.mekhontsev.magicdesk;

import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/** One synthetic mouse stream per runtime. The lease, not an HTTP request, owns the button. */
final class AutomationPointer implements AutoCloseable {
    interface Target {
        /** Local observation only. A retired endpoint has already released its button. */
        boolean retired();
        void press(int x, int y) throws Exception;
        void move(int x, int y) throws Exception;
        void finish(boolean cancel) throws Exception;
    }
    interface Gesture { DesktopAutomationResult run() throws JSONException; }
    private static final int TIMEOUT = 30000;
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, r -> {
        Thread thread = new Thread(r, "MagicDeskPointerExpiry");
        thread.setDaemon(true);
        return thread;
    });
    private volatile Hold active;
    private boolean singleGesture;
    private volatile boolean closed;

    AutomationPointer() {
        timer.setRemoveOnCancelPolicy(true);
        timer.setKeepAliveTime(60, TimeUnit.SECONDS);
        timer.allowCoreThreadTimeOut(true);
    }

    DesktopAutomationResult execute(Object owner, String name, JSONObject args) throws JSONException {
        try {
            JSONObject state = switch (name) {
                case "input.pointer_down" -> {
                    requireIdle();
                    boolean secondary = "secondary".equals(args.optString("button", "primary"));
                    Target target = args.has("graphicsSessionId") ? AutomationGraphicsOutput.pointer(args, secondary)
                            : androidTarget(AutomationJsonArguments.requiredInt(args, "displayId"), secondary);
                    yield press(owner, target, args.getInt("x"), args.getInt("y"));
                }
                case "input.pointer_move" -> update(owner, args.getString("leaseId"),
                        args.getInt("x"), args.getInt("y"), false, false);
                case "input.pointer_up" -> update(owner, args.getString("leaseId"),
                        null, null, true, args.optBoolean("cancel", false));
                default -> throw new IllegalArgumentException("Invalid pointer operation");
            };
            return DesktopAutomationResult.success("pointer dispatched", state);
        } catch (IllegalArgumentException | JSONException bad) { throw bad; }
        catch (Exception failure) {
            return DesktopAutomationResult.failure(DesktopAutomationErrorCode.ACTION_FAILED, ShellAccess.usefulMessage(failure), false);
        }
    }

    private static Target androidTarget(int display, boolean secondary) throws java.io.IOException {
        return new Target() {
            private final android.os.Binder owner = new android.os.Binder();
            private final IPointerGesture gesture = ShellAccess.openPointerGesture(display, secondary
                    ? android.view.MotionEvent.BUTTON_SECONDARY : android.view.MotionEvent.BUTTON_PRIMARY, owner);
            public boolean retired() { return !gesture.asBinder().isBinderAlive(); }
            public void press(int x, int y) throws android.os.RemoteException { gesture.press(x, y); }
            public void move(int x, int y) throws android.os.RemoteException { gesture.move(x, y); }
            public void finish(boolean cancel) throws android.os.RemoteException { gesture.finish(cancel); }
        };
    }

    private final class Hold {
        final Object owner;
        final Target target;
        final String id = UUID.randomUUID().toString();
        int x, y;
        long deadline;
        ScheduledFuture<?> expiry;

        Hold(Object owner, Target target) { this.owner = owner; this.target = target; }

        void renew(int x, int y) {
            this.x = x;
            this.y = y;
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT);
            if (expiry != null) expiry.cancel(false);
            expiry = timer.schedule(() -> expire(this, false), TIMEOUT, TimeUnit.MILLISECONDS);
        }

        JSONObject state() throws JSONException {
            var data = new JSONObject().put("leaseId", id).put("x", x).put("y", y).put("held", active == this);
            if (active == this) data.put("expiresInMillis", TIMEOUT);
            return data;
        }
    }

    private synchronized void requireIdle() {
        if (closed || singleGesture || held()) throw new IllegalStateException("Automation pointer unavailable or already held");
    }

    DesktopAutomationResult once(Gesture gesture) throws JSONException {
        synchronized (this) {
            requireIdle();
            singleGesture = true;
        }
        try { return gesture.run(); }
        finally { synchronized (this) { singleGesture = false; } }
    }

    synchronized JSONObject press(Object owner, Target target, int x, int y) throws Exception {
        requireIdle();
        var hold = new Hold(owner, target);
        active = hold;
        try {
            target.press(x, y);
            hold.renew(x, y);
            return hold.state();
        } catch (Exception failure) {
            abort(hold, failure);
            throw failure;
        }
    }

    synchronized JSONObject update(Object owner, String id, Integer x, Integer y, boolean end, boolean cancel)
            throws Exception {
        if (closed || !held() || active.owner != owner || !active.id.equals(id))
            throw new IllegalArgumentException("Unknown or expired pointer lease");
        var hold = active;
        if (System.nanoTime() - hold.deadline >= 0) {
            expire(hold, true);
            throw new IllegalArgumentException("Expired pointer lease");
        }
        if (end) {
            forget(hold);
            hold.target.finish(cancel);
        } else {
            try {
                hold.target.move(x, y);
                hold.renew(x, y);
            } catch (Exception failure) {
                abort(hold, failure);
                throw failure;
            }
        }
        return hold.state();
    }

    private void forget(Hold hold) {
        active = null;
        if (hold.expiry != null) hold.expiry.cancel(false);
    }

    private void abort(Hold hold, Exception failure) {
        forget(hold);
        try { hold.target.finish(true); }
        catch (Exception cleanup) { ResourceCleanup.combine(failure, cleanup); }
    }

    private synchronized void expire(Hold hold, boolean force) {
        if (active != hold || !force && System.nanoTime() - hold.deadline < 0) return;
        forget(hold);
        if (hold.target.retired()) return;
        try { hold.target.finish(true); }
        catch (Exception error) { android.util.Log.w("MagicDeskInput", "Pointer cancellation failed", error); }
    }

    void revoke(Object owner) {
        Hold hold = active;
        if (hold != null && hold.owner == owner && !closed) {
            try { timer.execute(() -> expire(hold, true)); }
            catch (java.util.concurrent.RejectedExecutionException ignored) { /* runtime closing */ }
        }
    }

    synchronized boolean held() {
        if (active != null && active.target.retired()) forget(active);
        return active != null;
    }

    @Override public void close() {
        closed = true;
        Hold hold = active;
        if (hold != null) timer.execute(() -> expire(hold, true));
        timer.shutdown();
    }
}
