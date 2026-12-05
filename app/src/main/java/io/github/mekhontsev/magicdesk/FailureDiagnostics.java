package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Bounded cause summaries that survive Binder and truncated diagnostic stacks. */
final class FailureDiagnostics {
    private static final int MAX_CAUSES = 32;

    private FailureDiagnostics() { }

    static IllegalStateException binderFailure(final String operation, final Throwable cause) {
        // Parcel retains the exception message, but not its Java cause chain.
        return new IllegalStateException(operation + ": " + describe(cause, 1200), cause);
    }

    private enum End { LEAF, MATCH, TRUNCATED }

    private static End collect(Throwable cause, final Predicate<Throwable> stop,
            final List<Throwable> causes) {
        while (cause != null) {
            if (causes.size() == MAX_CAUSES) return End.TRUNCATED;
            for (int i = 0; i < causes.size(); i++) if (causes.get(i) == cause) return End.TRUNCATED;
            causes.add(cause);
            if (stop != null && stop.test(cause)) return End.MATCH;
            cause = cause.getCause();
        }
        return End.LEAF;
    }

    static boolean contains(final Throwable error, final Predicate<Throwable> match) {
        return collect(error, match, new ArrayList<>()) == End.MATCH;
    }

    static Throwable deepest(final Throwable error, final Predicate<Throwable> unwrap) {
        final List<Throwable> causes = new ArrayList<>();
        collect(error, unwrap == null ? null : unwrap.negate(), causes);
        return causes.isEmpty() ? null : causes.get(causes.size() - 1);
    }

    static Throwable deepest(final Throwable error) {
        return deepest(error, null);
    }

    static String rootMessage(final Throwable error) {
        final Throwable cause = deepest(error);
        final String message = cause.getMessage();
        return message == null || message.isEmpty() ? cause.getClass().getSimpleName() : message;
    }

    static String describe(final Throwable error, final int limit) {
        final List<Throwable> causes = new ArrayList<>();
        final boolean complete = collect(error, null, causes) == End.LEAF;
        final StringBuilder result = new StringBuilder();
        if (!complete) result.append("[cause chain incomplete] ");
        // Deepest cause first: wrapper stacks and messages must not hide the rejection.
        for (int index = causes.size() - 1; index >= 0 && result.length() < limit; index--) {
            if (index != causes.size() - 1) result.append(" <- ");
            final Throwable cause = causes.get(index);
            result.append(cause.getClass().getName());
            final String message = cause.getMessage();
            if (message != null && !message.isEmpty()) {
                result.append(": ").append(BoundedText.prefix(message, limit)
                        .replace('\n', ' ').replace('\r', ' ').replace('\0', ' '));
            }
        }
        return bounded(result.toString(), limit);
    }

    static String bounded(final String text, final int limit) {
        if (text.length() <= limit) return text;
        return BoundedText.prefix(text, Math.max(0, limit - 3))
                + ".".repeat(Math.min(3, Math.max(0, limit)));
    }

    static String commandChain(final Throwable error, final int messageLimit) {
        final List<Throwable> causes = new ArrayList<>();
        final boolean complete = collect(error, null, causes) == End.LEAF;
        final StringBuilder result = new StringBuilder();
        for (Throwable cause : causes) {
            if (result.length() > 0) result.append(" -> ");
            result.append(cause.getClass().getName());
            final String message = cause.getMessage();
            if (message != null && !message.isEmpty()) {
                result.append(": ").append(BoundedText.prefix(message, messageLimit)
                        .replace('\n', ' ').replace('\r', ' ').replace('\0', ' '));
                if (message.length() > messageLimit) result.append("...");
            }
        }
        if (!complete) result.append(" -> [cause chain incomplete]");
        return result.toString();
    }
}
