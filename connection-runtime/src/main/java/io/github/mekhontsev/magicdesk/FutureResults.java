package io.github.mekhontsev.magicdesk;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

public final class FutureResults {
    private FutureResults() { }

    /** Completing or cancelling the returned view cannot change the producer's result. */
    public static <T> CompletableFuture<T> view(CompletableFuture<T> producer) {
        return producer.thenApply(Function.identity());
    }

    public static <T> CompletableFuture<T> failed(Throwable cause) {
        var result = new CompletableFuture<T>();
        result.completeExceptionally(cause);
        return result;
    }
}
