package io.github.mekhontsev.magicdesk;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Single-owner registrations; queued callbacks are checked on the same lane as start and stop. */
public final class UiSubscriptions {
    private Scope current;

    public boolean isActive() { return current != null; }

    public void start(Consumer<Scope> setup) {
        if (current != null) return;
        final Scope scope = new Scope();
        current = scope;
        try {
            setup.accept(scope);
        } catch (RuntimeException | Error failure) {
            if (current == scope) current = null;
            ResourceCleanup.rollback(failure, scope::close);
            throw failure;
        }
    }

    public void stop() {
        final Scope scope = current;
        current = null;
        if (scope != null) scope.close();
    }

    public static final class Scope {
        private final ArrayDeque<Runnable> releases = new ArrayDeque<>();
        private boolean active = true;
        private Scope() {}
        public boolean isActive() { return active; }

        public void acquire(Runnable register, Runnable unregister) {
            if (!active) return;
            register.run();
            // Registration can synchronously deliver an event that removes the UI.
            if (active) releases.addFirst(unregister);
            else unregister.run();
        }

        public void observe(ContentResolver resolver, Runnable changed, Uri first, Uri... others) {
            register(resolver, new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override public void onChange(boolean selfChange) { if (active) changed.run(); }
            }, first, others);
        }

        void observeOn(ContentResolver resolver, Executor owner, Runnable changed, Uri first, Uri... others) {
            register(resolver, new ContentObserver(null) {
                @Override public void onChange(boolean selfChange) {
                    owner.execute(() -> { if (active) changed.run(); });
                }
            }, first, others);
        }

        private void register(ContentResolver resolver, ContentObserver observer, Uri first, Uri[] others) {
            acquire(() -> resolver.registerContentObserver(first, false, observer),
                    () -> resolver.unregisterContentObserver(observer));
            // Android unregisters all URIs for this observer together.
            for (Uri uri : others) {
                if (!active) return;
                resolver.registerContentObserver(uri, false, observer);
            }
        }

        public void receive(Context context, String action, Consumer<Intent> changed) {
            receive(context, new IntentFilter(action), changed);
        }

        void receive(Context context, IntentFilter actions, Consumer<Intent> changed) {
            final var receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context ignored, Intent intent) {
                    if (active) changed.accept(intent);
                }
            };
            acquire(() -> context.registerReceiver(receiver, actions, Context.RECEIVER_NOT_EXPORTED),
                    () -> context.unregisterReceiver(receiver));
        }

        private void close() {
            if (!active) return;
            active = false;
            try { ResourceCleanup.all(releases, Runnable::run, null); }
            finally { releases.clear(); }
        }
    }
}
