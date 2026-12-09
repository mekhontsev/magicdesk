package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Orders Start search candidates by match quality, then by the latest recorded launch.
 * A whole label and a label prefix come first, then word-prefix matches of the label and of
 * its keywords, and only then substrings inside words. Each query word must start a word for
 * a word-prefix match, so "dis set" finds "Display settings" but "b" prefers "Bluetooth" to
 * "Ubuntu". An Android package name is not a description: only its last segment, which
 * usually names the application ("settings" in com.android.settings), counts as a keyword
 * word, and the rest matches only as a substring.
 */
final class StartSearchRanking {
    static final int NO_MATCH = Integer.MAX_VALUE;
    static final int EXACT = 0;
    static final int LABEL_PREFIX = 1;
    static final int LABEL_WORDS = 2;
    static final int KEYWORD_WORDS = 3;
    static final int LABEL_SUBSTRING = 4;
    static final int KEYWORD_SUBSTRING = 5;

    /** A matching item, its match rank and its latest launch time (0 if never). */
    record Result(StartMenuEntry entry, int rank, long lastUsed) { }

    /** Best match first; within a rank the most recently used, then by kind and label. */
    static final Comparator<Result> ORDER = Comparator
            .comparingInt(Result::rank)
            .thenComparing(Comparator.comparingLong(Result::lastUsed).reversed())
            .thenComparingInt(result -> result.entry().kind.ordinal())
            .thenComparing(result -> result.entry().label, String.CASE_INSENSITIVE_ORDER);

    private final String mQuery;
    private final List<String> mTerms;
    private final Map<String, Long> mLastUsed = new HashMap<>();

    StartSearchRanking(final String query, final List<RecentApplicationStore.Entry> recents) {
        mQuery = normalize(query);
        mTerms = words(mQuery);
        for (final RecentApplicationStore.Entry recent : recents) {
            for (final String key : keys(recent)) mLastUsed.merge(key, recent.lastUsed(), Math::max);
        }
    }

    String query() { return mQuery; }

    int match(final String label, final String keywords) {
        return match(label, keywords, "");
    }

    int match(final String label, final String keywords, final String packageName) {
        if (mQuery.isEmpty()) return NO_MATCH;
        final String name = normalize(label);
        if (name.equals(mQuery)) return EXACT;
        if (name.startsWith(mQuery)) return LABEL_PREFIX;
        if (startsWords(label)) return LABEL_WORDS;
        if (startsWords(keywords) || startsWords(packageName.substring(packageName.lastIndexOf('.') + 1))) {
            return KEYWORD_WORDS;
        }
        if (name.contains(mQuery)) return LABEL_SUBSTRING;
        return normalize(keywords).contains(mQuery) || normalize(packageName).contains(mQuery)
                ? KEYWORD_SUBSTRING : NO_MATCH;
    }

    /** The ranked item, or null if it does not match. */
    Result result(final StartMenuEntry entry, final String keywords, final String packageName) {
        final int rank = match(entry.label, keywords, packageName);
        return rank == NO_MATCH ? null : new Result(entry, rank, lastUsed(entry));
    }

    /** The latest launch of this item in the current history, or 0 if it has none. */
    long lastUsed(final StartMenuEntry entry) {
        if (entry.recent != null) return entry.recent.lastUsed();
        long result = 0;
        if (entry.app != null && entry.app.reference != null) {
            result = Math.max(result, mLastUsed.getOrDefault("app|" + entry.app.reference.persistentKey(), 0L));
        }
        if (entry.builtIn != null) {
            result = Math.max(result, mLastUsed.getOrDefault("target|" + entry.builtIn.launchTarget.stableKey(), 0L));
        }
        if (entry.desktopApplication != null) {
            final String key = sourceKey(entry.desktopApplication.desktopFilePath, entry.desktopApplication.shortcut);
            if (key != null) result = Math.max(result, mLastUsed.getOrDefault(key, 0L));
        }
        return result;
    }

    private boolean startsWords(final String value) {
        if (mTerms.isEmpty()) return false;
        final List<String> words = words(value);
        for (final String term : mTerms) {
            boolean found = false;
            for (final String word : words) {
                if (word.startsWith(term)) { found = true; break; }
            }
            if (!found) return false;
        }
        return true;
    }

    private static List<String> keys(final RecentApplicationStore.Entry recent) {
        final List<String> keys = new ArrayList<>(3);
        final DesktopApplicationShortcut shortcut = recent.shortcut();
        final String source = sourceKey(recent.sourcePath(), shortcut);
        if (source != null) keys.add(source);
        if (shortcut.defaultLaunch && shortcut.launchTarget != null) {
            keys.add("target|" + shortcut.launchTarget.stableKey());
            if (shortcut.application != null) {
                final AppReference reference = AppReference.forTarget(shortcut.application, shortcut.launchTarget);
                if (reference != null) keys.add("app|" + reference.persistentKey());
            }
        }
        return keys;
    }

    /** A file-backed entry is identified by its file; a file-less Intent entry by its Intent. */
    private static String sourceKey(final String path, final DesktopApplicationShortcut shortcut) {
        if (!path.isEmpty()) return "path|" + path;
        return shortcut.hasIntentLaunch() && shortcut.launchTarget == null ? "intent|" + shortcut.intentUri : null;
    }

    /**
     * Lower-case runs of letters and digits; a lower-to-upper case change also starts a word,
     * so "LibreOffice" has the words "libre" and "office". Scripts without spaces form one word.
     */
    static List<String> words(final String value) {
        final List<String> words = new ArrayList<>();
        if (value == null) return words;
        final StringBuilder word = new StringBuilder();
        int previous = 0;
        for (int index = 0; index < value.length(); ) {
            final int code = value.codePointAt(index);
            index += Character.charCount(code);
            final boolean part = Character.isLetterOrDigit(code);
            if (!part || (Character.isUpperCase(code) && Character.isLowerCase(previous))) {
                if (word.length() > 0) words.add(word.toString().toLowerCase(Locale.ROOT));
                word.setLength(0);
            }
            if (part) word.appendCodePoint(code);
            previous = code;
        }
        if (word.length() > 0) words.add(word.toString().toLowerCase(Locale.ROOT));
        return words;
    }

    static String normalize(final String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
