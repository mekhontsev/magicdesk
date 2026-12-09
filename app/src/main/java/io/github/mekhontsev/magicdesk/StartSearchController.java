package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/** Owns the asynchronous, shell-backed part of Start search. */
final class StartSearchController implements AutoCloseable {
    interface Listener {
        void onResultsChanged();
    }

    private static final int MAX_FILE_RESULTS = 24;
    private static final long FILE_SEARCH_DEBOUNCE_MILLIS = 180L;

    private final Activity mContext;
    private final StartMenuScope mScope;
    private final Supplier<List<StartMenuEntry>> mEntries;
    private final Listener mListener;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mWorker;
    private final FileManagerSearchController mFileSearch;
    private final List<StartMenuEntry> mLocalResults = new ArrayList<>();
    private final List<StartMenuEntry> mFileResults = new ArrayList<>();
    private final Set<String> mDesktopApplicationPaths =
            new LinkedHashSet<>();
    private final Runnable mStartFileSearch = this::startFileSearch;
    private final AndroidSettingsPages mSettings;

    private StartSearchRanking mRanking = new StartSearchRanking("", List.of());
    private String mQuery = "";
    private boolean mClosed;

    StartSearchController(
            final Activity context,
            final StartMenuScope scope,
            final Supplier<List<StartMenuEntry>> entries,
            final Listener listener) {
        mContext = context;
        mScope = scope;
        mEntries = entries;
        mListener = listener;
        if (scope == StartMenuScope.APPLICATIONS) {
            mWorker = null;
            mFileSearch = null;
            mSettings = null;
            return;
        }
        mSettings = new AndroidSettingsPages(context);
        mWorker =
            Executors.newSingleThreadExecutor(runnable -> {
                final Thread thread = new Thread(
                        runnable, "MagicDeskStartSearch");
                thread.setDaemon(true);
                return thread;
            });
        mFileSearch = new FileManagerSearchController(
                context,
                mWorker,
                new FileManagerSearchController.Listener() {
                    @Override
                    public void onSearchBatch(
                            final List<ShellFileInfo> matches) {
                        if (mClosed || matches == null) {
                            return;
                        }
                        for (final ShellFileInfo match : matches) {
                            if (!mDesktopApplicationPaths.contains(
                                    match.absolutePath)) {
                                mFileResults.add(StartMenuEntry.file(match));
                            }
                        }
                        sortFileResults();
                        mListener.onResultsChanged();
                    }

                    @Override
                    public void onSearchFinished(
                            final boolean successful,
                            final boolean truncated,
                            final String message) {
                        if (!mClosed) {
                            mListener.onResultsChanged();
                        }
                    }

                    @Override
                    public void onSearchStartFailed(
                            final Throwable error) {
                        if (!mClosed) {
                            mListener.onResultsChanged();
                        }
                    }
                });
    }

    /**
     * {@code recents} is the launch history of the current Start destination, newest first. The
     * caller renders local results on return; only asynchronous file changes notify it.
     */
    void update(final String query, final List<RecentApplicationStore.Entry> recents) {
        if (mClosed) {
            return;
        }
        mRanking = new StartSearchRanking(query, recents);
        mQuery = mRanking.query();
        mLocalResults.clear();
        mFileResults.clear();
        mDesktopApplicationPaths.clear();
        mHandler.removeCallbacks(mStartFileSearch);
        if (mFileSearch != null) {
            mFileSearch.cancel();
        }
        if (mQuery.isEmpty()) {
            return;
        }
        final List<StartSearchRanking.Result> candidates = new ArrayList<>();
        collectEntries(mEntries.get(), candidates);
        if (mScope == StartMenuScope.DESKTOP) {
            collectSettings(candidates);
            collectActions(candidates);
        }
        candidates.sort(StartSearchRanking.ORDER);
        for (final StartSearchRanking.Result candidate : candidates) mLocalResults.add(candidate.entry());
        if (mFileSearch != null && mQuery.length() >= 2 && ShellAccess.isReady()) {
            mHandler.postDelayed(
                    mStartFileSearch,
                    FILE_SEARCH_DEBOUNCE_MILLIS);
        }
    }

    List<StartMenuEntry> results(final int limit) {
        if (limit <= 0) {
            return Collections.emptyList();
        }
        final List<StartMenuEntry> result = new ArrayList<>(Math.min(
                limit, mLocalResults.size() + mFileResults.size()));
        for (final StartMenuEntry local : mLocalResults) {
            if (result.size() >= limit) {
                return result;
            }
            result.add(local);
        }
        for (final StartMenuEntry file : mFileResults) {
            if (result.size() >= limit) {
                break;
            }
            result.add(file);
        }
        return result;
    }

    void pause() {
        mHandler.removeCallbacks(mStartFileSearch);
        if (mFileSearch != null) {
            mFileSearch.cancel();
        }
    }

    @Override
    public void close() {
        if (mClosed) {
            return;
        }
        mClosed = true;
        mHandler.removeCallbacks(mStartFileSearch);
        if (mFileSearch != null) {
            mFileSearch.close();
            mWorker.shutdownNow();
        }
    }

    private void collectEntries(final List<StartMenuEntry> entries, final List<StartSearchRanking.Result> candidates) {
        final Set<AppLaunchTarget> targets = new LinkedHashSet<>();
        for (final StartMenuEntry entry : entries) {
            // Desktop search lists each settings page once, ranked by its own launch history.
            if (mSettings != null && entry.recent != null
                    && AndroidSettingsPages.isPage(entry.recent.shortcut(), entry.recent.sourcePath())) {
                continue;
            }
            add(candidates, entry, keywords(entry), packageName(entry));
            if (entry.app != null) { targets.add(entry.app.launchTarget); }
            if (entry.desktopApplication != null) {
                mDesktopApplicationPaths.add(entry.desktopApplication.desktopFilePath);
                if (entry.desktopApplication.shortcut.defaultLaunch)
                    targets.add(entry.desktopApplication.shortcut.launchTarget);
            }
        }
        if (mScope == StartMenuScope.APPLICATIONS) {
            return;
        }
        for (final BuiltInDesktopAppCatalog.Entry entry
                : BuiltInDesktopAppCatalog.searchEntries()) {
            if (targets.contains(entry.launchTarget)) {
                continue;
            }
            final String label = mContext.getString(entry.fallbackLabelResId);
            add(candidates, StartMenuEntry.builtIn(label, entry), "magicdesk", "");
        }
    }

    /**
     * Shown details and hidden keywords. A Desktop Entry's own Exec line is searchable, but not
     * a generated launch recipe: its wrapper words, such as "set" or "DISPLAY", describe no item.
     */
    static String keywords(final StartMenuEntry entry) {
        final String described = entry.app != null ? entry.keywords : entry.detail + " " + entry.keywords;
        final var application = entry.desktopApplication;
        return application == null || application.shortcut.literalExec ? described
                : described + " " + application.shortcut.exec;
    }

    /** An Android application's package name, which identifies it but does not describe it. */
    static String packageName(final StartMenuEntry entry) {
        return entry.app != null ? entry.app.packageName : "";
    }

    private void collectSettings(final List<StartSearchRanking.Result> candidates) {
        final String detail = mContext.getString(R.string.start_detail_settings);
        for (final AndroidSettingsPages.Page page : AndroidSettingsPages.PAGES) {
            final String label = mContext.getString(page.label());
            final int rank = mRanking.match(label, detail + " settings " + page.keywords());
            // Only matching pages are resolved, so typing does not query every page.
            if (rank == StartSearchRanking.NO_MATCH || mSettings.provider(page).isEmpty()) continue;
            final StartMenuEntry entry = StartMenuEntry.setting(page, label, detail, mSettings.iconPackage(page));
            candidates.add(new StartSearchRanking.Result(entry, rank, mRanking.lastUsed(entry)));
        }
    }

    private void collectActions(final List<StartSearchRanking.Result> candidates) {
        addAction(candidates, R.string.action_show_desktop, StartMenuEntry.Action.SHOW_DESKTOP, "windows home");
        addAction(candidates, R.string.action_screenshot, StartMenuEntry.Action.SCREENSHOT, "capture print screen");
        addAction(candidates,
                R.string.action_record_screen,
                StartMenuEntry.Action.SCREEN_RECORDING,
                "capture video stop recording");
    }

    private void addAction(
            final List<StartSearchRanking.Result> candidates,
            final int labelResId,
            final StartMenuEntry.Action action,
            final String keywords) {
        add(candidates, StartMenuEntry.action(mContext.getString(labelResId), action), keywords, "");
    }

    private void add(final List<StartSearchRanking.Result> candidates, final StartMenuEntry entry,
            final String keywords, final String packageName) {
        final StartSearchRanking.Result result = mRanking.result(entry, keywords, packageName);
        if (result != null) candidates.add(result);
    }

    private void sortFileResults() {
        mFileResults.sort(Comparator
                .comparingInt((StartMenuEntry result) -> rank(result.label))
                .thenComparing(result -> result.label, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(result -> result.detail));
    }

    /** Files rank by name with the same rules as item labels. */
    private int rank(final String label) {
        return mRanking.match(label, "");
    }

    private void startFileSearch() {
        if (!mClosed && mFileSearch != null
                && mQuery.length() >= 2 && ShellAccess.isReady()) {
            mFileSearch.start(
                    ProfileSharedStorage.app().desktop,
                    mQuery,
                    false,
                    MAX_FILE_RESULTS);
        }
    }
}
