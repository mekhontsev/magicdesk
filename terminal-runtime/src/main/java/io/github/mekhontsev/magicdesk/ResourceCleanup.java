package io.github.mekhontsev.magicdesk;

import java.util.function.Consumer;

/** Release every owner in iteration order; rollback preserves the original failure. */
final class ResourceCleanup {
    private ResourceCleanup() { }

    static void run(Runnable... actions) {
        all(java.util.Arrays.asList(actions), Runnable::run, null);
    }

    static void rollback(Throwable cause, Runnable... actions) {
        all(java.util.Arrays.asList(actions), Runnable::run, java.util.Objects.requireNonNull(cause));
    }

    /** Publish the lifetime end after all releases, including when a release fails. */
    static void finish(java.util.concurrent.CompletableFuture<Void> ended, Throwable cause, Runnable... actions) {
        try {
            all(java.util.Arrays.asList(actions), Runnable::run, cause);
        } catch (RuntimeException | Error error) {
            ended.completeExceptionally(error);
            throw error;
        }
        if (cause == null) ended.complete(null); else ended.completeExceptionally(cause);
    }

    static <T> void all(Iterable<T> owned, Consumer<T> release, Throwable primary) {
        Throwable failure = primary;
        for (T item : owned) {
            try { release.accept(item); }
            catch (RuntimeException | Error error) {
                failure = combine(failure, error);
            }
        }
        if (primary == null) rethrowUnchecked(failure);
    }

    static <T extends Throwable> T combine(T primary, T additional) {
        if (primary == null) return additional;
        if (additional != null && primary != additional) primary.addSuppressed(additional);
        return primary;
    }

    static void rethrowUnchecked(Throwable failure) {
        if (failure instanceof RuntimeException error) throw error;
        if (failure instanceof Error error) throw error;
    }
}
