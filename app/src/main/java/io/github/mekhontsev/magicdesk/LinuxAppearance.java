package io.github.mekhontsev.magicdesk;

import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import io.github.mekhontsev.magicdesk.hosted.HostedColorScheme;
import java.io.Closeable;
import java.util.function.IntConsumer;

/** One configuration subscription per retained application session, without Desktop prerequisites. */
final class LinuxAppearance implements Closeable, ComponentCallbacks {
    private final Context context;
    private final IntConsumer sink;
    private int current = -1;
    private boolean registered;
    private volatile boolean closed;

    private LinuxAppearance(Context context, IntConsumer sink) {
        this.context = context.getApplicationContext();
        this.sink = sink;
    }

    /** Started on the configuration dispatch thread. The session may close on another thread. */
    static void follow(Context context, OperationResources owner, IntConsumer sink) {
        var slot = owner.reserve();
        try {
            var subscription = new LinuxAppearance(context, sink);
            slot.attach(subscription);
            subscription.start();
        } catch (RuntimeException | Error failure) {
            ResourceCleanup.all(java.util.List.of(slot), OperationResources.Slot::close, failure);
            if (failure instanceof Error fatal) throw fatal;
            android.util.Log.w("LinuxAppearance", "Cannot observe Android theme", failure);
        }
    }

    private void start() {
        synchronized (this) {
            if (closed) return;
            context.registerComponentCallbacks(this);
            registered = true;
        }
        publish(read(context));
    }

    private void publish(int value) {
        if (!closed && current != value) {
            sink.accept(value);
            current = value;
        }
    }
    static int read(Context context) { return resolve(context.getResources().getConfiguration().uiMode); }
    static int resolve(int uiMode) {
        return switch (uiMode & Configuration.UI_MODE_NIGHT_MASK) {
            case Configuration.UI_MODE_NIGHT_YES -> HostedColorScheme.DARK;
            case Configuration.UI_MODE_NIGHT_NO -> HostedColorScheme.LIGHT;
            default -> HostedColorScheme.NONE;
        };
    }
    @Override public void onConfigurationChanged(Configuration configuration) {
        try { publish(resolve(configuration.uiMode)); }
        catch (RuntimeException failure) {
            android.util.Log.w("LinuxAppearance", "Cannot deliver Android theme", failure);
        }
    }
    @Override public void onLowMemory() { }
    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            if (!registered) return;
        }
        context.unregisterComponentCallbacks(this);
    }
}
