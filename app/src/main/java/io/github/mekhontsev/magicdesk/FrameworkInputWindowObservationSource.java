package io.github.mekhontsev.magicdesk;

import android.util.Log;
import android.util.Pair;
import android.graphics.Region;
import android.os.IBinder;
import android.view.InputWindowHandle;
import android.window.WindowInfosListener;

import java.io.Closeable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Event source for SurfaceFlinger's committed input-window topology. */
final class FrameworkInputWindowObservationSource implements Closeable,
        InputFocusCommitAwaiter.EventSource {
    interface Listener {
        void onInputWindowsChanged(FrameworkInputWindowState.Snapshot snapshot);
    }

    private static final String TAG = "MagicDeskInputWindows";
    private static final AtomicLong EVENTS = new AtomicLong();
    private static final AtomicLong WAITS = new AtomicLong();
    private static final AtomicLong TIMEOUTS = new AtomicLong();
    private static final InputWindowHandleAdapter HANDLE_ADAPTER =
            InputWindowHandleAdapter.create();
    private static final AtomicBoolean READ_ERROR_REPORTED =
            new AtomicBoolean();

    private static final AtomicInteger ACTIVE_SOURCES = new AtomicInteger();
    private static volatile String sLastState = "not-started";
    private static volatile String sLastError = "none";

    private final Object mLock = new Object();
    private final LatestOperationSerializer mPublications = new LatestOperationSerializer();
    private final Listener mObservationListener;
    private final WindowInfosListener mWindowInfosListener =
            new WindowInfosListener() {
        @Override
        public void onWindowInfosChanged(
                final InputWindowHandle[] inputWindowHandles,
                final WindowInfosListener.DisplayInfo[] displayInfos) {
            publish(mPublications.supersede(), inputWindowHandles);
        }
    };

    private boolean mRegistered;
    private boolean mStarting;
    private boolean mClosed;
    private long mGeneration;
    private volatile FrameworkInputWindowState.Snapshot mLatestSnapshot =
            FrameworkInputWindowState.Snapshot.unavailable();

    FrameworkInputWindowObservationSource(final Listener listener) {
        mObservationListener = listener;
    }

    void start() {
        final LatestOperationSerializer.Ticket initialPublication;
        synchronized (mLock) {
            if (mClosed || mRegistered || mStarting) {
                return;
            }
            mStarting = true;
            initialPublication = mPublications.supersede();
        }
        try {
            final Pair<InputWindowHandle[], WindowInfosListener.DisplayInfo[]>
                    initial = mWindowInfosListener.register();
            final boolean closed;
            synchronized (mLock) {
                closed = mClosed;
                if (!closed) {
                    mRegistered = true;
                    ACTIVE_SOURCES.incrementAndGet();
                    sLastState = "registered";
                    sLastError = "none";
                }
            }
            if (closed) {
                mWindowInfosListener.unregister();
                return;
            }
            if (initial != null && initial.first != null) {
                publish(initialPublication, initial.first);
            }
        } catch (RuntimeException | LinkageError error) {
            synchronized (mLock) {
                if (!mClosed) {
                    mLatestSnapshot = FrameworkInputWindowState.Snapshot.unavailable();
                    sLastState = mRegistered ? "sample-unavailable" : "unavailable";
                    sLastError = usefulMessage(error);
                }
            }
            Log.w(TAG, "input-window events unavailable", error);
        } finally {
            synchronized (mLock) {
                mStarting = false;
            }
        }
    }

    @Override
    public long checkpoint() {
        synchronized (mLock) {
            return mGeneration;
        }
    }

    @Override
    public boolean isAvailable() {
        synchronized (mLock) {
            return mRegistered && !mClosed;
        }
    }

    @Override
    public boolean awaitChangeAfter(
            final long checkpoint,
            final long timeoutMillis,
            final BooleanSupplier cancelled) throws InterruptedException {
        if (timeoutMillis <= 0L) {
            throw new IllegalArgumentException(
                    "input-window event timeout must be positive");
        }
        final long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        synchronized (mLock) {
            if (!mRegistered || mClosed) {
                return false;
            }
            WAITS.incrementAndGet();
            // EVENT_WAIT: input-window commit or caller cancellation; expiry
            // leaves focus unconfirmed. Cancellation never advances generation.
            while (mRegistered && !mClosed && !cancelled.getAsBoolean()
                    && mGeneration <= checkpoint) {
                final long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    TIMEOUTS.incrementAndGet();
                    return false;
                }
                EventDrivenWaits.await(
                        mLock,
                        EventDrivenWaits.Reason.INPUT_WINDOW_COMMIT,
                        Math.max(1L,
                                TimeUnit.NANOSECONDS.toMillis(
                                        remainingNanos)));
            }
            return mRegistered && !mClosed && !cancelled.getAsBoolean() && mGeneration > checkpoint;
        }
    }

    void wakeWaiters() {
        synchronized (mLock) {
            mLock.notifyAll();
        }
    }

    @Override
    public void close() {
        final boolean unregister;
        synchronized (mLock) {
            if (mClosed) {
                return;
            }
            mClosed = true;
            mPublications.invalidate();
            unregister = mRegistered;
            if (unregister) ACTIVE_SOURCES.decrementAndGet();
            sLastState = "closed";
            mRegistered = false;
            mLatestSnapshot = FrameworkInputWindowState.Snapshot.unavailable();
            mLock.notifyAll();
        }
        if (unregister) {
            try {
                mWindowInfosListener.unregister();
            } catch (RuntimeException | LinkageError error) {
                Log.w(TAG, "could not unregister input-window events", error);
            }
        }
    }

    FrameworkInputWindowState.Snapshot latestSnapshot() {
        return mLatestSnapshot;
    }

    /** One request-scoped publication, independent of a Desktop observer. */
    static IBinder focusedWindowForInputMethod(int displayId) throws Exception {
        if (displayId < 0) throw new IllegalArgumentException("input display is required");
        final Object lock = new Object();
        final InputWindowHandle[][] observed = new InputWindowHandle[1][];
        final WindowInfosListener listener = new WindowInfosListener() {
            @Override public void onWindowInfosChanged(InputWindowHandle[] windows, DisplayInfo[] displays) {
                synchronized (lock) {
                    observed[0] = windows;
                    lock.notifyAll();
                }
            }
        };
        final var initial = listener.register();
        try {
            final InputWindowHandle[] windows;
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            synchronized (lock) {
                // register() can return an empty cache before the first Binder publication.
                if (observed[0] == null && initial != null && initial.first != null && initial.first.length != 0)
                    observed[0] = initial.first;
                // EVENT_WAIT: first input-window publication; expiry rejects the keyboard request.
                while (observed[0] == null) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) throw new IllegalStateException("input-window observation timed out");
                    EventDrivenWaits.await(lock, EventDrivenWaits.Reason.INPUT_WINDOW_COMMIT,
                            Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
                }
                windows = observed[0];
            }
            return selectInputMethodWindow(windows, displayId);
        } finally {
            listener.unregister();
        }
    }

    private static IBinder selectInputMethodWindow(InputWindowHandle[] windows, int displayId)
            throws ReflectiveOperationException {
        for (var handle : windows) {
            if (handle == null) continue;
            final var window = HANDLE_ADAPTER.read(handle);
            if (window.displayId != displayId || !window.isFocusCandidate()) continue;
            // Never fall through a focused system window or a tokenless target to an app behind it.
            final int type = window.type;
            if (type < 1 || type >= 2000) throw new IllegalStateException("focused window is not an application");
            IBinder token = (IBinder) InputWindowHandle.class.getMethod("getWindowToken").invoke(handle);
            if (token == null) throw new IllegalStateException("focused window has no input-method endpoint");
            return token;
        }
        throw new IllegalStateException("no focused application on the controlled display");
    }

    /** On-demand geometry observation; the caller owns cancellation and its deadline. */
    static Closeable observeTouchableRegion(IBinder window, int displayId, Region expected,
            Consumer<Throwable> completion) throws ReflectiveOperationException {
        if (window == null || displayId < 0 || expected == null)
            throw new IllegalArgumentException("A window, display and input region are required");
        var token = InputWindowHandle.class.getMethod("getWindowToken");
        var display = InputWindowHandle.class.getField("displayId");
        var region = InputWindowHandle.class.getField("touchableRegion");
        var config = InputWindowHandle.class.getField("inputConfig");
        var finished = new AtomicBoolean();
        var listener = new WindowInfosListener() {
            @Override public void onWindowInfosChanged(InputWindowHandle[] handles,
                    WindowInfosListener.DisplayInfo[] displays) {
                try {
                    if (hasTouchableRegion(handles, token, display, region, config,
                            window, displayId, expected) && finished.compareAndSet(false, true))
                        completion.accept(null);
                } catch (ReflectiveOperationException | RuntimeException error) {
                    if (finished.compareAndSet(false, true)) completion.accept(error);
                }
            }
        };
        var initial = listener.register();
        try {
            if (initial != null) listener.onWindowInfosChanged(initial.first, initial.second);
        } catch (RuntimeException error) {
            listener.unregister();
            throw error;
        }
        return () -> { finished.set(true); listener.unregister(); };
    }

    private static boolean hasTouchableRegion(InputWindowHandle[] handles, Method token,
            Field display, Field region, Field config, IBinder window, int displayId,
            Region expected) throws ReflectiveOperationException {
        if (handles == null) return false;
        for (var handle : handles) {
            // Ignore hidden/no-channel surfaces and mirror clones of the same window.
            if (handle != null && display.getInt(handle) == displayId
                    && (config.getInt(handle) & (1 | 2 | 65_536)) == 0
                    && window.equals(token.invoke(handle))
                    && expected.equals(region.get(handle))) return true;
        }
        return false;
    }

    static String diagnostics() {
        return "activeSources=" + ACTIVE_SOURCES.get() + ", lastState=" + sLastState
                + ", events=" + EVENTS.get()
                + ", waits=" + WAITS.get()
                + ", timeouts=" + TIMEOUTS.get()
                + ", lastError=" + sLastError;
    }

    private void publish(
            final LatestOperationSerializer.Ticket publication,
            final InputWindowHandle[] handles) {
        mPublications.executeIfCurrent(publication, () -> publishCurrent(handles));
    }

    private void publishCurrent(final InputWindowHandle[] handles) {
        final FrameworkInputWindowState.Snapshot snapshot =
                snapshotFromHandles(handles);
        synchronized (mLock) {
            if (mClosed || !(mStarting || mRegistered)) {
                return;
            }
            mLatestSnapshot = snapshot;
            mGeneration++;
            EVENTS.incrementAndGet();
            mLock.notifyAll();
        }
        if (mObservationListener != null) {
            try {
                mObservationListener.onInputWindowsChanged(snapshot);
            } catch (RuntimeException error) {
                Log.w(TAG, "input-window observer failed", error);
            }
        }
    }

    private static String usefulMessage(final Throwable error) {
        if (error == null) {
            return "unknown";
        }
        final String message = error.getMessage();
        return message == null || message.isEmpty()
                ? error.getClass().getSimpleName() : message;
    }

    private static FrameworkInputWindowState.Snapshot snapshotFromHandles(
            final InputWindowHandle[] handles) {
        if (!HANDLE_ADAPTER.available || handles == null) {
            return FrameworkInputWindowState.Snapshot.unavailable();
        }
        final List<FrameworkInputWindowState.Window> windows =
                new ArrayList<>(handles.length);
        for (final InputWindowHandle handle : handles) {
            if (handle == null) {
                continue;
            }
            try {
                windows.add(HANDLE_ADAPTER.read(handle));
            } catch (ReflectiveOperationException | RuntimeException error) {
                if (READ_ERROR_REPORTED.compareAndSet(false, true)) {
                    Log.w(TAG, "could not read input-window state", error);
                }
                return FrameworkInputWindowState.Snapshot.unavailable();
            }
        }
        return FrameworkInputWindowState.fromWindows(windows);
    }

    private static final class InputWindowHandleAdapter {
        final Field displayId;
        final Field packageName;
        final Field name;
        final Field ownerUid;
        final Field inputConfig;
        final Field layoutParamsType;
        final boolean available;

        private InputWindowHandleAdapter(
                final Field displayId,
                final Field packageName,
                final Field name,
                final Field ownerUid,
                final Field inputConfig,
                final Field layoutParamsType) {
            this.displayId = displayId;
            this.packageName = packageName;
            this.name = name;
            this.ownerUid = ownerUid;
            this.inputConfig = inputConfig;
            this.layoutParamsType = layoutParamsType;
            available = true;
        }

        private InputWindowHandleAdapter() {
            displayId = null;
            packageName = null;
            name = null;
            ownerUid = null;
            inputConfig = null;
            layoutParamsType = null;
            available = false;
        }

        static InputWindowHandleAdapter create() {
            try {
                final Class<?> type = InputWindowHandle.class;
                return new InputWindowHandleAdapter(
                        type.getField("displayId"),
                        type.getField("packageName"),
                        type.getField("name"),
                        type.getField("ownerUid"),
                        type.getField("inputConfig"),
                        type.getField("layoutParamsType"));
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "typed input-window fields unavailable", error);
                return new InputWindowHandleAdapter();
            }
        }

        FrameworkInputWindowState.Window read(final InputWindowHandle handle)
                throws ReflectiveOperationException {
            return new FrameworkInputWindowState.Window(
                    displayId.getInt(handle),
                    stringValue(packageName.get(handle)),
                    stringValue(name.get(handle)),
                    ownerUid.getInt(handle),
                    inputConfig.getInt(handle),
                    layoutParamsType.getInt(handle));
        }

        private static String stringValue(final Object value) {
            return value instanceof String ? (String) value : "";
        }
    }
}
