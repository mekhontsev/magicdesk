package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.GridView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Shared Start contents. Each host owns a separate instance and launch destination. */
final class StartMenuContent {
    interface Host {
        ApplicationCatalog.Snapshot catalog();
        List<AppItem> apps();
        default List<DesktopApplicationRepository.Entry> desktopApplications() {
            return java.util.Collections.emptyList();
        }
        default boolean hasRunningSection() { return false; }
        default List<StartMenuEntry> runningEntries() { return List.of(); }
        default String runningAppsError() { return ""; }
        default void addApplications(List<StartMenuEntry> entries) {
            catalog().addApplications(entries, apps(), desktopApplications());
        }
        default void onSectionShown(int section) { }
        DesktopAutomationUiRegistry automation();
        void open(StartMenuEntry result, StartDisplaySelector.Target destination,
                DesktopLaunchPresentation presentation);
        void dismiss();
        default void clearAppContext(View view) { }
        default void appContext(View view, StartMenuEntry entry, Runnable removeRecent) { }
        default void fileActions(ApplicationContextMenu menu, DesktopFile file) { }
        default void populateTools(LinearLayout parent, int spacing, boolean capture) { }
        default void requestSearchFocus() { }
        default boolean mouseTouch(MotionEvent event) { return false; }
        default boolean mouseMotion(MotionEvent event) { return false; }
    }

    static final int MENU_RECENT = 0;
    static final int MENU_APPS = 1;
    static final int MENU_TOOLS = 2;
    static final int MENU_CAPTURE = 3;
    static final int MENU_RUNNING = 4;

    private final Activity mActivity;
    private final Host mHost;
    private final StartMenuScope mScope;
    private final DesktopUiFactory mUi;
    private final StartSearchController mSearchController;
    private final ApplicationCatalog mCatalog;
    private final Runnable mCatalogListener = this::catalogChanged;
    private ApplicationCatalog.Snapshot mObservedCatalog;

    private LinearLayout mPanel;
    private LinearLayout mTabs;
    private Button mAppsTab;
    private final StartSourceSelector mSources;
    private StartEntrySource mVisibleSource = StartEntrySource.ALL;
    private LinearLayout mBody;
    private EditText mSearch;
    private LinearLayout mSearchRow;
    private ImageButton mClearRecent;
    private StartLaunchControls mLaunchControls;
    private boolean mFocusable = true;
    private static final int SOURCE_MODE = 10;
    private int mMode = MENU_RECENT;
    private int mPage;
    private int mSearchSelection;
    private String mSearchQuery = "";
    private int mColumns = 3;
    private int mRows = 3;
    private GridView mEntriesView;
    private List<StartMenuEntry> mVisibleEntries = List.of();
    private int mEntriesMode, mEntriesStart;
    private boolean mPrepared, mReleased;
    private ShellComposition.Start mAppearance;
    private final Runnable mAppearanceChanged = this::appearanceChanged;
    private final java.util.function.Consumer<RecentLaunchScope> mRecentChanged = this::recentChanged;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener mPinsChanged =
            (preferences, key) -> {
                if (mPrepared && !mReleased && mSearchQuery.trim().isEmpty() && isCatalogSection()) renderBody();
            };

    private boolean isCatalogSection() {
        return mMode == MENU_APPS || mMode >= SOURCE_MODE;
    }

    private void recentChanged(RecentLaunchScope scope) {
        if (mReleased || !mPrepared || scope != mLaunchControls.recentScope()) return;
        mSearchController.update(mSearchQuery);
        renderBody();
    }

    StartMenuContent(
            final Activity activity,
            final DesktopUiFactory ui,
            final StartMenuScope scope,
            final Host host) {
        mHost = host;
        mScope = scope;
        mAppearance = AppearanceStore.current(activity).composition().start();
        mMode = scope == StartMenuScope.APPLICATIONS ? MENU_APPS : MENU_RECENT;
        if (mAppearance.sections().stream().noneMatch(section -> sectionMode(section) == mMode)) mMode = firstAppsMode();
        mActivity = activity;
        mSources = new StartSourceSelector(activity, scope);
        mCatalog = ApplicationCatalog.get(activity);
        mUi = ui;
        mSearchController = new StartSearchController(
                activity, scope, () -> entries(mMode, true),
                this::onSearchResultsChanged);
    }

    // The touch observer only enables IME display; EditText retains click handling.
    @SuppressLint("ClickableViewAccessibility")
    LinearLayout create() {
        final LinearLayout menu = new LinearLayout(mActivity) {
            // Child application windows bypass the host Activity dispatch path.
            @Override
            public boolean dispatchTouchEvent(final MotionEvent event) {
                if (mHost.mouseTouch(event)) {
                    return true;
                }
                return super.dispatchTouchEvent(event);
            }

            @Override
            public boolean dispatchGenericMotionEvent(
                    final MotionEvent event) {
                if (mHost.mouseMotion(event)) {
                    return true;
                }
                return super.dispatchGenericMotionEvent(event);
            }

            @Override
            public void onWindowFocusChanged(final boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                if (hasWindowFocus && mScope == StartMenuScope.DESKTOP) {
                    StartMenuContent.this.focusSearch();
                }
            }
        };
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setPadding(dp(14), dp(14), dp(14), dp(12));
        if (mScope == StartMenuScope.DESKTOP) {
            menu.setBackground(mUi.rounded(
                    UiColor.PANEL, dp(18),
                    UiColor.ACCENT));
        }
        mSearch = new EditText(mActivity);
        final int searchHint = mScope == StartMenuScope.APPLICATIONS
                ? R.string.search_phone_apps_hint : R.string.search_apps_hint;
        mSearch.setHint(searchHint);
        UiAppearance.hint(mSearch, UiColor.MUTED);
        UiAppearance.text(mSearch, UiColor.TEXT);
        mSearch.setTextSize(14);
        mSearch.setSingleLine(true);
        mSearch.setShowSoftInputOnFocus(false);
        mSearch.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                mSearch.setShowSoftInputOnFocus(true);
            }
            return false;
        });
        mSearch.setPaddingRelative(dp(12), dp(8), dp(48), dp(8));
        UiAppearance.component(mSearch, ShellControls.Role.SEARCH_FIELD);
        final var clearSearch = searchButton(R.drawable.ic_close, R.string.action_clear_search, "start.search.clear",
                () -> {
                    mSearch.getText().clear();
                    focusSearch();
                });
        clearSearch.setVisibility(View.GONE);
        mSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(
                    final CharSequence text,
                    final int start,
                    final int count,
                    final int after) {
            }

            @Override
            public void onTextChanged(
                    final CharSequence text,
                    final int start,
                    final int before,
                    final int count) {
                mSearchQuery = text == null ? "" : text.toString();
                clearSearch.setVisibility(mSearchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                mSearchSelection = 0;
                mSearchController.update(mSearchQuery);
                renderBody();
            }

            @Override
            public void afterTextChanged(final Editable editable) {
            }
        });
        mSearch.setOnKeyListener((view, keyCode, event) ->
                handleSearchKey(keyCode, event));
        mSearch.setOnClickListener(view -> {
            focusSearch();
            mSearch.setShowSoftInputOnFocus(true);
            final android.view.inputmethod.InputMethodManager keyboard =
                    mActivity.getSystemService(android.view.inputmethod.InputMethodManager.class);
            if (keyboard != null) {
                keyboard.showSoftInput(mSearch,
                        android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        });
        mHost.automation().register(
                mSearch,
                "start.search",
                "text_field",
                mActivity.getString(searchHint));

        final LinearLayout content = new LinearLayout(mActivity);
        mSearchRow = new LinearLayout(mActivity);
        mSearchRow.setGravity(Gravity.CENTER_VERTICAL);
        final var field = new FrameLayout(mActivity);
        field.addView(mSearch, new FrameLayout.LayoutParams(-1, -1));
        field.addView(clearSearch, new FrameLayout.LayoutParams(dp(48), -1, Gravity.END));
        mSearchRow.addView(field, new LinearLayout.LayoutParams(0, dp(48), 1));
        final var refresh = searchButton(R.drawable.ic_file_refresh, R.string.action_refresh,
                "start.refresh", this::refreshEntries);
        mSearchRow.addView(refresh, new LinearLayout.LayoutParams(dp(48), dp(48)));
        mClearRecent = searchButton(R.drawable.ic_file_delete, R.string.action_clear_recent,
                "start.recent.clear", this::confirmClearRecent);
        mSearchRow.addView(mClearRecent, new LinearLayout.LayoutParams(dp(48), dp(48)));
        mLaunchControls = new StartLaunchControls(mActivity, mUi, mHost.automation(), this::destinationChanged);
        content.setOrientation(LinearLayout.VERTICAL);
        mTabs = new LinearLayout(mActivity);
        mTabs.setOrientation(LinearLayout.HORIZONTAL);
        mTabs.setGravity(Gravity.CENTER_VERTICAL);
        var tabScroll = new android.widget.HorizontalScrollView(mActivity);
        tabScroll.setFillViewport(true);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.addView(mTabs);
        content.addView(tabScroll, new LinearLayout.LayoutParams(-1, -2));
        final var searchParams = new LinearLayout.LayoutParams(-1, -2);
        searchParams.topMargin = dp(10);
        content.addView(mSearchRow, searchParams);
        final var launchParams = new LinearLayout.LayoutParams(-1, dp(52));
        launchParams.topMargin = dp(8);
        content.addView(mLaunchControls.view(), launchParams);
        mBody = new LinearLayout(mActivity);
        mBody.setOrientation(LinearLayout.VERTICAL);
        content.addView(mBody, new LinearLayout.LayoutParams(-1, 0, 1));
        final LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        contentParams.setMargins(0, dp(10), 0, 0);
        menu.addView(content, contentParams);
        mPanel = menu;
        AppearanceStore.listen(mAppearanceChanged);
        mHost.automation().register(
                menu, "panel.start", "panel", "Start");
        return menu;
    }

    private ImageButton searchButton(int icon, int label, String id, Runnable action) {
        final var button = new ImageButton(mActivity);
        final String description = mActivity.getString(label);
        button.setImageDrawable(UiAppearance.symbol(mActivity, icon, UiColor.TEXT));
        button.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setOnClickListener(view -> action.run());
        mHost.automation().register(button, id, "button", description);
        return button;
    }

    void render() {
        if (mTabs == null) return;
        mSources.dismiss();
        mAppsTab = null;
        mTabs.removeAllViews();
        for (var section : mAppearance.sections()) {
            if (section == ShellComposition.Section.RUNNING && !mHost.hasRunningSection()) continue;
            if (section == ShellComposition.Section.TOOLS && mScope != StartMenuScope.DESKTOP) continue;
            int title = StartSourceSelector.title(section);
            final var params = new LinearLayout.LayoutParams(-2, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            params.setMargins(dp(2), 0, dp(2), 0);
            Button tab = createTab(title, sectionMode(section));
            if (section == ShellComposition.Section.APPS && mMode == MENU_APPS) {
                mAppsTab = tab;
                mSources.attach(tab, mUi, this::applicationEntries, this::sourceChanged);
            }
            mTabs.addView(tab, params);
        }
        final boolean utility = isUtilityMode(mMode);
        mSearchRow.setVisibility(utility ? View.GONE : View.VISIBLE);
        mLaunchControls.view().setVisibility(utility ? View.GONE : View.VISIBLE);
        if (utility) {
            mEntriesView = null;
            mBody.removeAllViews();
            addTools(mMode == MENU_CAPTURE);
            return;
        }
        renderBody();
    }

    void showSection(final int mode) {
        mMode = mode == MENU_APPS ? firstAppsMode() : mode;
        mPage = 0;
        mSearchSelection = 0;
        mSearchQuery = "";
        if (mSearch != null && mSearch.length() > 0) {
            mSearch.setText("");
        }
        prepare(mFocusable);
        mHost.onSectionShown(mode);
    }

    private void refreshEntries() {
        if (mMode == MENU_RUNNING) mHost.onSectionShown(mMode);
        else if (mMode == MENU_APPS && mSources.inProot()) mSources.refreshProot();
        else mCatalog.refreshApplications();
    }

    private void sourceChanged() {
        if (!mPrepared || mReleased || mMode != MENU_APPS) return;
        mEntriesView = null;
        mPage = 0;
        mSearchSelection = 0;
        mSearchController.update(mSearchQuery);
        renderBody();
    }

    boolean isUtilityVisible() {
        return isUtilityMode(mMode);
    }

    void prepare(final boolean focusable) {
        mFocusable = focusable;
        mLaunchControls.refresh();
        mSearch.setShowSoftInputOnFocus(false);
        mSearchController.update(mSearchQuery);
        if (!mPrepared) {
            mPrepared = true;
            mCatalog.subscribe(mCatalogListener);
            RecentApplications.subscribe(mRecentChanged);
            StartPins.preferences(mActivity).registerOnSharedPreferenceChangeListener(mPinsChanged);
            mCatalog.refresh();
            mObservedCatalog = mCatalog.snapshot();
            RecentApplications.refresh(mActivity, () -> {
                if (mReleased || !mPrepared) return;
                mSearchController.update(mSearchQuery);
                renderBody();
            });
        }
        render();
    }

    private List<StartMenuEntry> applicationEntries() {
        List<StartMenuEntry> result = new ArrayList<>();
        mHost.addApplications(result);
        result.addAll(mCatalog.profileEntries().other());
        return result;
    }

    private StartEntrySource.Listing entries(int section, boolean search) {
        if (section == MENU_APPS) {
            var separate = mSources.separateListing();
            if (separate != null) return separate;
        }
        if (!search && section == MENU_RUNNING)
            return new StartEntrySource.Listing(StartEntrySource.ALL, mHost.runningEntries());
        if (!search && section == MENU_RECENT) return new StartEntrySource.Listing(StartEntrySource.ALL,
                RecentApplications.entries(mLaunchControls.recentScope()).stream()
                        .map(entry -> StartMenuEntry.recent(entry, mHost.apps())).toList());
        List<StartMenuEntry> result = applicationEntries();
        String ownPackage = mActivity.getPackageName();
        var source = section >= SOURCE_MODE
                ? new StartEntrySource(ShellComposition.Section.values()[section - SOURCE_MODE], null)
                : section == MENU_APPS ? mSources.selection(result, ownPackage) : StartEntrySource.ALL;
        if (search && source.equals(StartEntrySource.ALL)) {
            for (var recent : RecentApplications.entries(mLaunchControls.recentScope())) {
                boolean inCatalog = !recent.sourcePath().isEmpty() && result.stream().anyMatch(entry ->
                        entry.desktopApplication != null && entry.desktopApplication.desktopFilePath.equals(recent.sourcePath()));
                boolean androidApp = recent.shortcut().defaultLaunch && result.stream().anyMatch(entry ->
                        entry.app != null && entry.app.reference != null && entry.app.reference.equals(
                                AppReference.forTarget(recent.shortcut().application, recent.shortcut().launchTarget)));
                if (!inCatalog && !androidApp) result.add(StartMenuEntry.recent(recent, mHost.apps()));
            }
        }
        return source.listing(ApplicationCatalog.sortedUnique(result), ownPackage);
    }

    private void destinationChanged() {
        mPage = 0;
        mSearchSelection = 0;
        mSearchController.update(mSearchQuery);
        renderBody();
    }

    private void catalogChanged() {
        if (mReleased || !mPrepared) return;
        final var next = mCatalog.snapshot();
        final var previous = mObservedCatalog;
        mObservedCatalog = next;
        if (previous != null && previous.android().entries() == next.android().entries()
                && previous.android().ready() == next.android().ready()
                && previous.termux().entries() == next.termux().entries()
                && previous.guest().entries() == next.guest().entries()
                && (mMode != MENU_APPS || mSources.pending(previous) == mSources.pending(next))
                && (next.android().ready() || (previous.android().loading() == next.android().loading()
                        && previous.android().error().equals(next.android().error())))) {
            return;
        }
        mSearchController.update(mSearchQuery);
        renderBody();
    }

    void pause() {
        if (!mPrepared) return;
        mPrepared = false;
        mCatalog.unsubscribe(mCatalogListener);
        RecentApplications.unsubscribe(mRecentChanged);
        StartPins.preferences(mActivity).unregisterOnSharedPreferenceChangeListener(mPinsChanged);
        mLaunchControls.dismiss();
        mSources.dismiss();
        mSearch.setShowSoftInputOnFocus(false);
        mSearchController.pause();
    }

    void release() {
        AppearanceStore.unlisten(mAppearanceChanged);
        mReleased = true;
        mPrepared = false;
        mCatalog.unsubscribe(mCatalogListener);
        RecentApplications.unsubscribe(mRecentChanged);
        StartPins.preferences(mActivity).unregisterOnSharedPreferenceChangeListener(mPinsChanged);
        mLaunchControls.dismiss();
        mSources.dismiss();
        mSearchController.close();
        mEntriesView = null;
        mVisibleEntries = List.of();
    }

    private static int sectionMode(ShellComposition.Section section) {
        return switch (section) { case RECENT -> MENU_RECENT; case APPS -> MENU_APPS; case RUNNING -> MENU_RUNNING; case TOOLS -> MENU_TOOLS; default -> SOURCE_MODE + section.ordinal(); };
    }

    private int firstAppsMode() {
        return mAppearance.sections().stream().filter(s -> s == ShellComposition.Section.APPS || s.source())
                .mapToInt(StartMenuContent::sectionMode).findFirst().orElse(MENU_APPS);
    }

    private void appearanceChanged() {
        final var next = AppearanceStore.current(mActivity).composition().start();
        if (next.equals(mAppearance)) return;
        mAppearance = next;
        if (next.sections().stream().noneMatch(section -> sectionMode(section) == (mMode == MENU_CAPTURE ? MENU_TOOLS : mMode))) mMode = firstAppsMode();
        if (mPrepared) render();
    }

    StartDisplaySelector.Target destination() { return mLaunchControls.target(); }
    DesktopLaunchPresentation presentation() { return mLaunchControls.presentation(); }

    void focusSearch() {
        if (!mFocusable || isUtilityMode(mMode) || mSearch == null) {
            return;
        }
        mSearch.requestFocus();
        mSearch.setSelection(mSearch.length());
    }

    private static String scrolledEntryKey(GridView grid, List<StartMenuEntry> entries) {
        // At the top, keep the start of the list visible, including newly pinned entries.
        if (grid == null || grid.getChildCount() == 0 || !grid.canScrollVertically(-1)) return null;
        int first = grid.getFirstVisiblePosition();
        return first >= 0 && first < entries.size() ? entries.get(first).stableKey() : null;
    }

    private void renderBody() {
        if (mClearRecent != null) {
            mClearRecent.setVisibility(mMode == MENU_RECENT ? View.VISIBLE : View.GONE);
            boolean enabled = !RecentApplications.entries(mLaunchControls.recentScope()).isEmpty();
            mClearRecent.setEnabled(enabled);
            mClearRecent.setAlpha(enabled ? 1f : .4f);
        }
        if (mBody == null || isUtilityMode(mMode)) {
            return;
        }
        String anchor = mEntriesMode == mMode && mAppearance.navigation() == ShellComposition.Navigation.SCROLL
                ? scrolledEntryKey(mEntriesView, mVisibleEntries) : null;
        int anchorOffset = anchor == null ? 0 : mEntriesView.getChildAt(0).getTop();
        mEntriesView = null;
        mBody.removeAllViews();

        final var snapshot = mCatalog.snapshot();
        final var androidApps = snapshot.android();
        boolean browsing = mSearchQuery.trim().isEmpty();
        boolean pendingSource = mMode == MENU_APPS && mSources.pending(snapshot);
        var listing = browsing ? entries(mMode, false) : null;
        List<StartMenuEntry> menuApps = !browsing ? List.of() : isCatalogSection()
                ? StartPins.ordered(mActivity, listing.entries()) : listing.entries();
        var source = browsing ? listing.source() : mSearchController.source();
        if (mScope == StartMenuScope.DESKTOP && !source.equals(mVisibleSource))
            mSearch.setHint(source.equals(StartEntrySource.ALL) ? R.string.search_apps_hint : R.string.search_phone_apps_hint);
        mVisibleSource = source;
        if (mMode == MENU_APPS && mAppsTab != null) {
            mSources.bind(mAppsTab, mVisibleSource);
            mHost.automation().register(mAppsTab, "start.tab.apps", "tab", mAppsTab.getText());
        }
        boolean waitingForAndroid = browsing
                ? (mMode == MENU_APPS && mVisibleSource.needsAndroid()) || mMode == sectionMode(ShellComposition.Section.ANDROID)
                : mVisibleSource.needsAndroid() && !mSearchController.hasResults();
        String sourceError = mMode == MENU_APPS ? mSources.error() : "";
        if (pendingSource || !sourceError.isEmpty() || (mMode != MENU_RUNNING && !androidApps.ready() && waitingForAndroid)) {
            final TextView status = new TextView(mActivity);
            status.setText(!sourceError.isEmpty() ? sourceError : pendingSource || androidApps.error().isEmpty()
                    ? mActivity.getString(R.string.apps_loading) : androidApps.error());
            UiAppearance.text(status, UiColor.MUTED);
            status.setTextSize(14);
            status.setGravity(Gravity.CENTER);
            mBody.addView(status, new LinearLayout.LayoutParams(-1, 0, 1));
            mHost.automation().register(status, "start.catalog", "status", status.getText().toString());
            return;
        }

        if (!browsing) {
            renderSearchResults();
            return;
        }

        final String recentError = mMode == MENU_RECENT ? RecentApplications.error(mLaunchControls.recentScope())
                : mMode == MENU_RUNNING ? mHost.runningAppsError() : "";
        if (menuApps.isEmpty() || !recentError.isEmpty()) {
            final TextView empty = new TextView(mActivity);
            empty.setText(recentError.isEmpty() ? mActivity.getString(mMode == MENU_RECENT
                    ? R.string.recent_apps_empty
                    : R.string.status_no_apps) : recentError);
            UiAppearance.text(empty, UiColor.MUTED);
            empty.setTextSize(14);
            empty.setGravity(Gravity.CENTER);
            mBody.addView(empty, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
            return;
        }
        final boolean list = mAppearance.presentation() == ShellComposition.Presentation.LIST;
        final boolean pages = mAppearance.navigation() == ShellComposition.Navigation.PAGES;
        final int pageSize = pages ? getPageSize() : menuApps.size();
        final int pageCount = Math.max(
                1, (menuApps.size() + pageSize - 1) / pageSize);
        if (mPage >= pageCount) {
            mPage = pageCount - 1;
        }
        if (mPage < 0) {
            mPage = 0;
        }
        final GridView grid = new GridView(mActivity) {
            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                super.onLayout(changed, left, top, right, bottom);
                updateEntryCapacity(this);
            }
        };
        grid.setNumColumns(list ? 1 : getColumnCount());
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(mAppearance.gapDp()));
        grid.setVerticalSpacing(dp(mAppearance.gapDp()));
        grid.setSelector(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        final int start = mPage * pageSize;
        final int end = Math.min(menuApps.size(), start + pageSize);
        final List<StartMenuEntry> entries = List.copyOf(menuApps.subList(start, end));
        mVisibleEntries = entries; mEntriesStart = start; mEntriesMode = mMode; mEntriesView = grid;
        grid.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return entries.size(); }
            @Override public Object getItem(int position) { return entries.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
                return list ? createSearchRow(entries.get(position), false, recycled) : createAppTile(entries.get(position), recycled);
            }
        });
        final LinearLayout.LayoutParams gridParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        gridParams.setMargins(0, dp(8), 0, dp(8));
        mBody.addView(grid, gridParams);
        if (pages) addPager(pageCount);
        if (anchor != null) for (int i = 0; i < entries.size(); i++) {
            if (anchor.equals(entries.get(i).stableKey())) {
                restoreEntryAnchor(grid, i, anchorOffset);
                break;
            }
        }
    }

    private void restoreEntryAnchor(GridView grid, int position, int offset) {
        // GridView resolves its actual column count during measurement, before restoring selection.
        grid.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                grid.removeOnLayoutChangeListener(this);
                if (grid != mEntriesView || mReleased || position >= grid.getCount()) return;
                // In touch mode GridView keeps no selected item, and a LAYOUT_SPECIFIC pass then asks the
                // adapter for position -1. Restore the scroll position without selecting in that case.
                if (grid.isInTouchMode()) grid.smoothScrollToPositionFromTop(position, offset, 0);
                else grid.setSelectionFromTop(position, offset);
            }
        });
    }

    private void updateEntryCapacity(GridView grid) {
        if (grid != mEntriesView || grid.getWidth() <= 0 || grid.getHeight() <= 0 || grid.getChildCount() == 0) return;
        boolean list = mAppearance.presentation() == ShellComposition.Presentation.LIST;
        int gap = dp(mAppearance.gapDp());
        int columns = list ? 1 : StartMenuLayout.columns(grid.getWidth(), dp(mAppearance.tileWidthDp()), dp(mAppearance.iconSizeDp() + 20), gap);
        int rows = StartMenuLayout.rows(grid.getHeight(), grid.getChildAt(0).getMeasuredHeight(), gap);
        if (columns == mColumns && rows == mRows) return;
        int first = mEntriesStart + grid.getFirstVisiblePosition();
        mColumns = columns; mRows = rows;
        mPage = mAppearance.navigation() == ShellComposition.Navigation.PAGES ? first / getPageSize() : 0;
        // Layout completion, not a timed settling delay; detached/replaced views discard the update.
        grid.post(() -> { if (grid == mEntriesView && grid.isAttachedToWindow()) renderBody(); });
    }

    private Button createTab(final int textResId, final int mode) {
        final Button button = mUi.actionButton(
                textResId,
                tabSelected(mode)
                        ? UiColor.ACCENT
                        : UiColor.SURFACE);
        UiAppearance.component(button, ShellControls.Role.TAB);
        button.setSelected(tabSelected(mode));
        button.setTextSize(11);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(
                dp(4),
                button.getPaddingTop(),
                dp(4),
                button.getPaddingBottom());
        button.setOnClickListener(view -> {
            mMode = mode;
            mPage = 0;
            if (isUtilityMode(mode)) {
                mSearchQuery = "";
                if (mSearch != null && mSearch.length() > 0) {
                    mSearch.setText("");
                }
            }
            if (!mFocusable && !isUtilityMode(mode)) {
                mHost.requestSearchFocus();
                return;
            }
            prepare(mFocusable);
            mHost.onSectionShown(mode);
        });
        mHost.automation().register(
                button,
                "start.tab." + modeName(mode),
                "tab",
                button.getText());
        return button;
    }

    private void addTools(boolean capture) {
        final LinearLayout tools = new LinearLayout(mActivity);
        tools.setOrientation(LinearLayout.VERTICAL);
        tools.setPadding(0, dp(14), 0, 0);
        mHost.populateTools(tools, dp(10), capture);

        final ScrollView scroll = new ScrollView(mActivity);
        scroll.setFillViewport(true);
        scroll.addView(tools, new ScrollView.LayoutParams(-1, -2));
        mBody.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private boolean tabSelected(final int mode) {
        return mMode == mode
                || (mode == MENU_TOOLS && mMode == MENU_CAPTURE);
    }

    private static boolean isUtilityMode(final int mode) {
        return mode == MENU_TOOLS
                || mode == MENU_CAPTURE;
    }

    private record EntryViews(ImageView icon, TextView name, TextView detail) { }

    private View createAppTile(final StartMenuEntry application, View recycled) {
        if (recycled instanceof LinearLayout tile && tile.getTag() instanceof EntryViews views) {
            bindEntry(tile, views, application, false);
            return tile;
        }
        final LinearLayout tile = new LinearLayout(mActivity);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(6), dp(5), dp(6), dp(5));
        UiAppearance.component(tile, ShellControls.Role.APP_TILE);
        tile.setClickable(true);
        tile.setFocusable(true);

        final ImageView icon = new ImageView(mActivity);
        tile.addView(icon, new LinearLayout.LayoutParams(dp(mAppearance.iconSizeDp()), dp(mAppearance.iconSizeDp())));

        final TextView label = new TextView(mActivity);
        UiAppearance.text(label, UiColor.TEXT);
        label.setTextSize(11);
        UiAppearance.componentText(label, ShellControls.Role.APP_TILE);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        final LinearLayout.LayoutParams labelParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        labelParams.setMargins(0, dp(4), 0, 0);
        tile.addView(label, labelParams);
        final TextView detail;
        if (application.task != null) {
            detail = new TextView(mActivity);
            detail.setGravity(Gravity.CENTER);
            detail.setTextSize(10);
            detail.setSingleLine(true);
            detail.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            UiAppearance.text(detail, UiColor.MUTED);
            tile.addView(detail, new LinearLayout.LayoutParams(-1, -2));
        } else detail = null;
        var views = new EntryViews(icon, label, detail); tile.setTag(views);
        bindEntry(tile, views, application, false);
        return tile;
    }

    private void addPager(final int pageCount) {
        final LinearLayout pager = new LinearLayout(mActivity);
        pager.setOrientation(LinearLayout.HORIZONTAL);
        pager.setGravity(Gravity.CENTER_VERTICAL);

        final Button previous = mUi.actionButton(
                R.string.action_previous,
                UiColor.SURFACE);
        previous.setEnabled(mPage > 0);
        previous.setOnClickListener(view -> {
            if (mPage > 0) {
                mPage--;
                renderBody();
            }
        });
        mHost.automation().register(
                previous, "start.page.previous", "button",
                previous.getText());
        pager.addView(previous, new LinearLayout.LayoutParams(
                dp(108), LinearLayout.LayoutParams.WRAP_CONTENT));

        final TextView page = new TextView(mActivity);
        page.setText(mActivity.getString(
                R.string.page_status,
                Integer.valueOf(mPage + 1),
                Integer.valueOf(pageCount)));
        UiAppearance.text(page, UiColor.MUTED);
        page.setTextSize(13);
        page.setGravity(Gravity.CENTER);
        pager.addView(page, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        final Button next = mUi.actionButton(
                R.string.action_next,
                UiColor.SURFACE);
        next.setEnabled(mPage + 1 < pageCount);
        next.setOnClickListener(view -> {
            if (mPage + 1 < pageCount) {
                mPage++;
                renderBody();
            }
        });
        mHost.automation().register(
                next, "start.page.next", "button", next.getText());
        pager.addView(next, new LinearLayout.LayoutParams(
                dp(108), LinearLayout.LayoutParams.WRAP_CONTENT));
        mBody.addView(pager, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void renderSearchResults() {
        final List<StartMenuEntry> matches =
                mSearchController.results(getSearchResultLimit());
        if (matches.isEmpty()) {
            final TextView empty = new TextView(mActivity);
            empty.setText(R.string.search_no_results);
            UiAppearance.text(empty, UiColor.MUTED);
            empty.setTextSize(14);
            empty.setGravity(Gravity.CENTER);
            mBody.addView(empty, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
            return;
        }
        final int visibleCount = matches.size();
        if (mSearchSelection >= visibleCount) {
            mSearchSelection = visibleCount - 1;
        }
        final LinearLayout list = new LinearLayout(mActivity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(8), 0, 0);
        for (int index = 0; index < visibleCount; index++) {
            list.addView(
                    createSearchRow(
                            matches.get(index),
                            index == mSearchSelection, null),
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp(StartMenuLayout.rowHeight(mAppearance.iconSizeDp()))));
        }
        final ScrollView scroll = new ScrollView(mActivity);
        scroll.addView(list, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        mBody.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private boolean handleSearchKey(
            final int keyCode,
            final KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
        }
        final List<StartMenuEntry> matches =
                mSearchController.results(getSearchResultLimit());
        final int visibleCount = matches.size();
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && !matches.isEmpty()) {
            mSearchSelection = Math.min(
                    visibleCount - 1, mSearchSelection + 1);
            renderBody();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && !matches.isEmpty()) {
            mSearchSelection = Math.max(0, mSearchSelection - 1);
            renderBody();
            return true;
        }
        if ((keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                && !matches.isEmpty()) {
            final StartMenuEntry result = matches.get(
                    Math.min(mSearchSelection, matches.size() - 1));
            openSearchResult(result);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            mHost.dismiss();
            return true;
        }
        return false;
    }

    private View createSearchRow(
            final StartMenuEntry result,
            final boolean selected, View recycled) {
        if (recycled instanceof LinearLayout row && row.getTag() instanceof EntryViews views) {
            bindEntry(row, views, result, selected);
            return row;
        }
        final LinearLayout row = new LinearLayout(mActivity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(5), dp(8), dp(5));
        UiAppearance.component(row, ShellControls.Role.APP_TILE);
        row.setSelected(selected);
        row.setClickable(true);
        row.setFocusable(true);

        final ImageView icon = new ImageView(mActivity);
        row.addView(icon, new LinearLayout.LayoutParams(dp(mAppearance.iconSizeDp()), dp(mAppearance.iconSizeDp())));

        final LinearLayout labels = new LinearLayout(mActivity);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(10), 0, 0, 0);
        final TextView name = new TextView(mActivity);
        UiAppearance.text(name, UiColor.TEXT);
        name.setTextSize(14);
        labels.setDuplicateParentStateEnabled(true);
        UiAppearance.componentText(name, ShellControls.Role.APP_TILE);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        final TextView detail = new TextView(mActivity);
        UiAppearance.text(detail, UiColor.MUTED);
        detail.setTextSize(10);
        detail.setSingleLine(true);
        detail.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        labels.addView(name);
        labels.addView(detail);
        row.addView(labels, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        var views = new EntryViews(icon, name, detail); row.setTag(views);
        bindEntry(row, views, result, selected);
        return row;
    }

    private void bindEntry(View view, EntryViews views, StartMenuEntry entry, boolean selected) {
        String label = mVisibleSource.label(entry);
        views.name().setText(label);
        if (views.detail() != null) views.detail().setText(entry.detail);
        bindIcon(views.icon(), entry);
        view.setSelected(selected);
        view.setContentDescription(label + ", " + entry.detail);
        view.setOnClickListener(v -> openSearchResult(entry));
        mHost.clearAppContext(view);
        view.setOnLongClickListener(null); view.setOnContextClickListener(null);
        bindContextMenu(view, entry);
        mHost.automation().register(view, "start.app." + DesktopAutomationUiRegistry.identitySegment(entry.stableKey()),
                "application", label, entry.app == null ? "" : entry.app.packageName, entry.task == null ? -1 : entry.task.taskId);
    }

    private int searchIcon(final StartMenuEntry result) {
        if (result.kind == StartMenuEntry.Kind.TERMINALS) { return R.drawable.ic_file_console; }
        if (result.file != null) {
            return FileIconResolver.forFile(
                    result.file.directory,
                    result.file.mimeType);
        }
        if (result.builtIn != null) {
            final AppLaunchTarget target = result.builtIn.launchTarget;
            if (BuiltInDesktopAppCatalog.filesTarget().equals(target)) {
                return R.drawable.ic_desktop_folder;
            }
            if (BuiltInDesktopAppCatalog.consoleTarget().equals(target)) {
                return R.drawable.ic_file_console;
            }
            if (BuiltInDesktopAppCatalog.taskManagerTarget().equals(target)) {
                return R.drawable.ic_sections;
            }
            return R.drawable.ic_settings;
        }
        if (result.action == StartMenuEntry.Action.SCREENSHOT) {
            return R.drawable.ic_camera;
        }
        if (result.action == StartMenuEntry.Action.SCREEN_RECORDING) {
            return R.drawable.ic_video;
        }
        return R.drawable.ic_show_desktop;
    }

    private void bindIcon(final ImageView icon, final StartMenuEntry entry) {
        ApplicationIconBinding.clear(icon);
        icon.setTag(entry);
        if (entry.app != null) { UiApplicationIcon.bind(icon, entry.app, UiColor.TEXT); }
        else if (entry.builtIn != null) { UiAppearance.icon(icon, searchIcon(entry), UiColor.TEXT); }
        else if (entry.desktopApplication != null) {
            ApplicationIconBinding.bind(icon, entry.desktopApplication.shortcut,
                    entry.recent == null ? null : entry.recent.termuxPackage());
        } else { UiAppearance.icon(icon, searchIcon(entry), UiColor.TEXT); }
    }

    private void bindContextMenu(View view, StartMenuEntry entry) {
        final RecentLaunchScope scope = mLaunchControls.recentScope();
        final Runnable removeRecent = entry.recent == null ? null : () ->
                RecentApplications.remove(mActivity, scope, entry.recent, this::recentEditCompleted);
        if (entry.app != null && entry.app.profile.serialNumber != AppProfile.current(mActivity).serialNumber) {
            view.setOnLongClickListener(anchor -> {
                final var menu = new ApplicationContextMenu(mActivity, anchor, entry.label, false, mHost.automation());
                menu.add(R.string.action_open, () -> mHost.open(entry, destination(), DesktopLaunchPresentation.automatic()));
                StartPins.addAction(mActivity, menu, entry);
                menu.show();
                return true;
            });
            view.setOnContextClickListener(View::performLongClick);
        } else if (entry.app != null) mHost.appContext(view, entry, removeRecent);
        else if (entry.desktopApplication != null) {
            var application = entry.desktopApplication;
            if (removeRecent != null || application.shortcut.hasExecLaunch()) {
                view.setOnLongClickListener(anchor -> {
                    final boolean userShortcut = application.shortcut.execBackend == DesktopExecBackend.TERMUX
                            && (entry.recent == null
                            || entry.recent.termuxPackage().equals(IntegrationPackage.TERMUX.selected()))
                            && mCatalog.snapshot().termux().entries().stream().anyMatch(current -> current.userShortcut
                                    && current.desktopFilePath.equals(application.desktopFilePath));
                    final boolean scale = GraphicalScaleDialog.supports(application.shortcut,
                            application.desktopFilePath);
                    final boolean export = LauncherEntries.exportable(application);
                    final var menu = new ApplicationContextMenu(mActivity, anchor, entry.label,
                            application.shortcut.hasExecLaunch(), mHost.automation());
                    StartLaunchControls.addMenuItems(menu, destination(), presentation(),
                            (target, selected) -> mHost.open(entry, target, selected));
                    StartPins.addAction(mActivity, menu, entry);
                    if (application.shortcut.guest != null && !application.desktopFilePath.isEmpty())
                        menu.add(R.string.guest_session_options, () -> {
                            try {
                                application.shortcut.guest.preferences(mActivity, application.shortcut.execBackend,
                                        application.desktopFilePath).show(mActivity, application.shortcut.name);
                            } catch (IllegalStateException unavailable) {
                                android.widget.Toast.makeText(mActivity, ShellAccess.usefulMessage(unavailable),
                                        android.widget.Toast.LENGTH_LONG).show();
                            }
                        });
                    if (scale) menu.add(R.string.app_presentation_scale,
                            () -> GraphicalScaleDialog.show(mActivity, application.shortcut,
                                    application.desktopFilePath,
                                    entry.recent == null ? null : entry.recent.termuxPackage()));
                    if (export) {
                        String endpoint = entry.recent == null ? null : entry.recent.termuxPackage();
                        if (PinnedEntryActivity.supported(mActivity)) menu.add(R.string.launcher_pin,
                                () -> PinnedEntryActivity.pin(mActivity, application, endpoint));
                        menu.add(R.string.launcher_export_title,
                                () -> LauncherExportActivity.open(mActivity, application, endpoint));
                    }
                    if (removeRecent != null) menu.add(R.string.action_remove_recent, removeRecent);
                    if (application.desktopFile != null) mHost.fileActions(menu, application.desktopFile);
                    if (userShortcut) menu.add(R.string.action_delete_shortcut,
                            () -> TermuxShortcutDialog.confirmDelete(mActivity, entry));
                    menu.show();
                    return true;
                });
                view.setOnContextClickListener(View::performLongClick);
            }
        } else if (entry.builtIn != null) {
            view.setOnLongClickListener(anchor -> {
                var menu = new ApplicationContextMenu(mActivity, anchor, entry.label, false, mHost.automation());
                StartPins.addAction(mActivity, menu, entry);
                menu.show();
                return true;
            });
            view.setOnContextClickListener(View::performLongClick);
        }
    }

    private void confirmClearRecent() {
        final RecentLaunchScope scope = mLaunchControls.recentScope();
        final var dialog = UiDialogs.builder(mActivity)
                .setTitle(R.string.action_clear_recent)
                .setMessage(scope == RecentLaunchScope.DESKTOP
                        ? R.string.clear_recent_desktop_confirmation : R.string.clear_recent_independent_confirmation)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_clear_recent, (confirm, which) ->
                        RecentApplications.clear(mActivity, scope, this::recentEditCompleted))
                .show();
        mHost.automation().register(dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE),
                "start.recent.clear.confirm", "button", mActivity.getString(R.string.action_clear_recent));
        mHost.automation().register(dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE),
                "start.recent.clear.cancel", "button", mActivity.getString(android.R.string.cancel));
    }

    private void recentEditCompleted(Throwable error) {
        if (error != null && !mActivity.isFinishing() && !mActivity.isDestroyed())
            android.widget.Toast.makeText(mActivity, mActivity.getString(R.string.recent_edit_failed,
                    ShellAccess.usefulMessage(error)), android.widget.Toast.LENGTH_LONG).show();
    }

    private static String modeName(final int mode) {
        if (mode >= SOURCE_MODE) return ShellComposition.Section.values()[mode - SOURCE_MODE].name().toLowerCase(java.util.Locale.ROOT);
        switch (mode) {
            case MENU_RUNNING:
                return "running";
            case MENU_RECENT:
                return "recent";
            case MENU_APPS:
                return "apps";
            case MENU_TOOLS:
                return "tools";
            case MENU_CAPTURE:
                return "capture";
            default:
                return Integer.toString(mode);
        }
    }

    private void openSearchResult(final StartMenuEntry result) {
        mHost.open(result, destination(), presentation());
    }

    private int getSearchResultLimit() {
        return Math.max(4, getRowCount() * 3);
    }

    private void onSearchResultsChanged() {
        if (mBody != null && !mSearchQuery.trim().isEmpty()) {
            renderBody();
        }
    }

    private int getColumnCount() {
        return mColumns;
    }

    private int getPageSize() {
        return getColumnCount() * getRowCount();
    }

    private int getRowCount() {
        return mRows;
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
