package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

/** Owns each App Function from cancellation registration through service shutdown. */
final class AppFunctionRequestQueue implements AutoCloseable {
    private final ExecutorService mExecutor;
    private final Set<FutureTask<Void>> mPending = new LinkedHashSet<>();
    private boolean mClosed;

    AppFunctionRequestQueue(final ExecutorService executor) {
        mExecutor = executor;
    }

    Request create(final Runnable action, final Consumer<Throwable> onFailure) {
        final Request request = new Request(action, onFailure);
        synchronized (this) {
            if (!mClosed) {
                mPending.add(request);
                return request;
            }
        }
        request.cancel(false);
        return request;
    }

    final class Request extends FutureTask<Void> {
        private final Consumer<Throwable> onFailure;

        private Request(Runnable action, Consumer<Throwable> onFailure) {
            super(action, null);
            this.onFailure = onFailure;
        }

        void submit() {
            if (isDone()) return;
            try { mExecutor.execute(this); }
            catch (RuntimeException error) { setException(error); }
        }

        @Override public void run() {
            final boolean closed;
            synchronized (AppFunctionRequestQueue.this) { closed = mClosed; }
            // close() can still be delivering a previous request's cancellation.
            if (closed) cancel(false);
            else super.run();
        }

        @Override protected void done() {
            synchronized (AppFunctionRequestQueue.this) { mPending.remove(this); }
            // Already terminal; get() cannot wait here.
            try { get(); }
            catch (ExecutionException error) { onFailure.accept(error.getCause()); }
            catch (CancellationException cancelled) { onFailure.accept(cancelled); }
            catch (InterruptedException impossible) {
                Thread.currentThread().interrupt();
                throw new AssertionError(impossible);
            }
        }
    }

    synchronized int pendingCount() {
        return mPending.size();
    }

    @Override
    public void close() {
        final ArrayList<FutureTask<Void>> pending;
        synchronized (this) {
            mClosed = true;
            pending = new ArrayList<>(mPending);
        }
        try {
            for (final FutureTask<Void> request : pending) {
                try {
                    request.cancel(true);
                } catch (RuntimeException ignored) {
                    // A failed client callback must not strand other requests.
                }
            }
        } finally {
            mExecutor.shutdownNow();
        }
    }
}
