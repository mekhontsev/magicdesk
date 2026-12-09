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
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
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
        default List<StartMenuEntry> entries(int section) {
            if (section == MENU_RUNNING) return runningEntries();
            return catalog().applications(apps(), desktopApplications());
        }
        default void onSectionShown(int section) { }
        default List<StartMenuEntry> searchEntries(int section) { return entries(MENU_APPS); }
        DesktopAutomationUiRegistry automation();
        void open(StartMenuEntry result, StartDisplaySelector.Target destination,
                DesktopLaunchPresentation presentation);
        void dismiss();
        default void clearAppContext(View view) { }
        default void appContext(View view, StartMenuEntry entry, Runnable removeRecent) { }
        /** Desktop Start pins a hosted application, started by {@code recipe}, to its taskbar. */
        default void taskbarPin(ApplicationContextMenu menu, RecentApplicationStore.Entry recipe) { }
        default void fileActions(ApplicationContextMenu menu, DesktopFile file) { }
        /** MagicDesk tools that are not launcher activities, listed in the MagicDesk section. */
        default List<StartMenuEntry> tools() { return List.of(); }
        default void populateCapture(LinearLayout parent, int spacing) { }
        /** Desktop Start ends with Settings and the power menu; other hosts have no footer. */
        default boolean hasFooter() { return false; }
        default void openSettings() { }
        default void showPowerMenu(View anchor) { }
        default void requestSearchFocus() { }
        default boolean mouseTouch(MotionEvent event) { return false; }
        default boolean mouseMotion(MotionEvent event) { return false; }
    }

    static final int MENU_APPS = 1;
    static final int MENU_CAPTURE = 3;
    static final int MENU_RUNNING = 4;
    /** Recent entries fill one grid row, or this many list rows. */
    private static final int RECENT_LIST_ROWS = 4;

    private final Activity mActivity;
    private final Host mHost;
    private final StartMenuScope mScope;
    private final DesktopUiFactory mUi;
    private final StartSearchController mSearchController;
    private final ApplicationCatalog mCatalog;
    private final Runnable mCatalogListener = this::catalogChanged;
    private ApplicationCatalog.Snapshot mObservedCatalog;

    private LinearLayout mPanel;
    private LinearLayout mContent;
    private LinearLayout mBody;
    private EditText mSearch;
    private LinearLayout mSearchRow;
    private StartLaunchControls mLaunchControls;
    private ImageButton mLaunchOptions;
    private boolean mFocusable = true;
    private int mMode = MENU_APPS;
    private int mPage;
    private int mSearchSelection;
    private String mSearchQuery = "";
    private int mColumns = 3;
    private int mRows = 3;
    /** Measured heights for page capacity; zero until the first layout. */
    private int mViewportHeight, mTileHeight, mHeaderHeight;
    private ListView mEntriesView;
    private List<Row> mVisibleRows = List.of();
    private int mEntriesMode;
    private boolean mPrepared, mReleased;
    private ShellComposition.Start mAppearance;
    private final Runnable mAppearanceChanged = this::appearanceChanged;
    private final java.util.function.Consumer<RecentLaunchScope> mRecentChanged = this::recentChanged;

    private void recentChanged(RecentLaunchScope scope) {
        if (mReleased || !mPrepared || scope != mLaunchControls.recentScope()) return;
        updateSearch();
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
        mActivity = activity;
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
            menu.setBackground(mUi.popupSurface());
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
        mSearch.setPaddingRelative(dp(14), dp(8), dp(48), dp(8));
        UiAppearance.component(mSearch, ShellControls.Role.SEARCH_FIELD);
        final var searchIcon = UiAppearance.symbol(mActivity, R.drawable.ic_search, UiColor.MUTED);
        searchIcon.setBounds(0, 0, dp(18), dp(18));
        mSearch.setCompoundDrawablesRelative(searchIcon, null, null, null);
        mSearch.setCompoundDrawablePadding(dp(10));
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
                updateSearch();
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

        mContent = new LinearLayout(mActivity);
        mSearchRow = new LinearLayout(mActivity);
        mSearchRow.setGravity(Gravity.CENTER_VERTICAL);
        final var field = new FrameLayout(mActivity);
        field.addView(mSearch, new FrameLayout.LayoutParams(-1, -1));
        field.addView(clearSearch, new FrameLayout.LayoutParams(dp(48), -1, Gravity.END));
        mSearchRow.addView(field, new LinearLayout.LayoutParams(0, dp(48), 1));
        final var refresh = searchButton(R.drawable.ic_file_refresh, R.string.action_refresh,
                "start.refresh", this::refreshEntries);
        mSearchRow.addView(refresh, new LinearLayout.LayoutParams(dp(48), dp(48)));
        mLaunchControls = new StartLaunchControls(mActivity, mUi, mHost.automation(), this::destinationChanged);
        if (mScope == StartMenuScope.DESKTOP) {
            // Desktop launches go to the current display by default; the choices stay one click away.
            mLaunchOptions = searchButton(R.drawable.ic_display, R.string.start_launch_options,
                    "start.launch_options", () -> mLaunchControls.showMenu(mLaunchOptions));
            mSearchRow.addView(mLaunchOptions, new LinearLayout.LayoutParams(dp(48), dp(48)));
            updateLaunchOptions();
        }
        mContent.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        contentParams.setMargins(0, dp(10), 0, 0);
        menu.addView(mContent, contentParams);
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
        if (mContent == null) {
            return;
        }
        mContent.removeAllViews();
        mBody = null;

        if (mHost.hasRunningSection()) {
            // The fullscreen Start has no taskbar, so it keeps a page of running windows.
            final LinearLayout tabs = new LinearLayout(mActivity);
            tabs.setOrientation(LinearLayout.HORIZONTAL);
            tabs.setGravity(Gravity.CENTER_VERTICAL);
            for (int mode : new int[] {MENU_APPS, MENU_RUNNING}) {
                final var params = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
                params.setMargins(dp(2), 0, dp(2), 0);
                tabs.addView(createTab(mode == MENU_APPS ? R.string.section_apps : R.string.section_running, mode), params);
            }
            final var tabParams = new LinearLayout.LayoutParams(-1, -2);
            tabParams.bottomMargin = dp(10);
            mContent.addView(tabs, tabParams);
        }

        if (mMode == MENU_CAPTURE) {
            addCapture();
            return;
        }

        if (mSearch != null) {
            mContent.addView(mSearchRow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            if (mLaunchOptions == null) {
                final var launchParams = new LinearLayout.LayoutParams(-1, dp(52));
                launchParams.topMargin = dp(8);
                mContent.addView(mLaunchControls.view(), launchParams);
            }
        }

        mBody = new LinearLayout(mActivity);
        mBody.setOrientation(LinearLayout.VERTICAL);
        mContent.addView(mBody, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        if (mHost.hasFooter()) addFooter();
        renderBody();
    }

    private void addFooter() {
        final LinearLayout footer = new LinearLayout(mActivity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        final var settings = footerButton(R.drawable.ic_settings, R.string.settings_title, "start.settings",
                view -> mHost.openSettings());
        footer.addView(settings, new LinearLayout.LayoutParams(-2, dp(40)));
        footer.addView(new View(mActivity), new LinearLayout.LayoutParams(0, 1, 1));
        final var power = footerButton(R.drawable.ic_power, R.string.action_power, "start.power",
                mHost::showPowerMenu);
        footer.addView(power, new LinearLayout.LayoutParams(-2, dp(40)));
        final var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(6);
        mContent.addView(footer, params);
    }

    private View footerButton(int icon, int label, String id, View.OnClickListener action) {
        final LinearLayout button = new LinearLayout(mActivity);
        button.setOrientation(LinearLayout.HORIZONTAL);
        button.setGravity(Gravity.CENTER_VERTICAL);
        button.setPadding(dp(10), 0, dp(12), 0);
        UiAppearance.component(button, ShellControls.Role.PANEL_BUTTON);
        button.setClickable(true);
        button.setFocusable(true);
        final ImageView image = new ImageView(mActivity);
        image.setImageDrawable(UiAppearance.symbol(mActivity, icon, UiColor.TEXT));
        button.addView(image, new LinearLayout.LayoutParams(dp(20), dp(20)));
        final TextView text = new TextView(mActivity);
        text.setText(label);
        text.setTextSize(13);
        UiAppearance.text(text, UiColor.TEXT);
        UiAppearance.componentText(text, ShellControls.Role.PANEL_BUTTON);
        text.setPadding(dp(8), 0, 0, 0);
        button.addView(text);
        final String description = mActivity.getString(label);
        button.setContentDescription(description);
        button.setOnClickListener(action);
        mHost.automation().register(button, id, "button", description);
        return button;
    }

    void showSection(final int mode) {
        mMode = mode;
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
        else mCatalog.refreshApplications();
    }

    /** The capture page has no search field to focus. */
    boolean isUtilityVisible() {
        return mMode == MENU_CAPTURE;
    }

    void prepare(final boolean focusable) {
        mFocusable = focusable;
        mCatalog.revalidateGuest();
        mLaunchControls.refresh();
        mSearch.setShowSoftInputOnFocus(false);
        updateSearch();
        if (!mPrepared) {
            mPrepared = true;
            mCatalog.subscribe(mCatalogListener);
            RecentApplications.subscribe(mRecentChanged);
            mCatalog.refresh();
            mObservedCatalog = mCatalog.snapshot();
            RecentApplications.refresh(mActivity, () -> {
                if (mReleased || !mPrepared) return;
                updateSearch();
                render();
            });
        }
        render();
    }

    private void updateSearch() {
        mSearchController.update(mSearchQuery, RecentApplications.entries(mLaunchControls.recentScope()));
    }

    private List<StartMenuEntry> recentEntries() {
        return RecentApplications.entries(mLaunchControls.recentScope())
                .stream().map(entry -> StartMenuEntry.recent(entry, mHost.apps())).toList();
    }

    private List<StartMenuEntry> entries(int section, boolean search) {
        if (section == MENU_RUNNING) return mHost.runningEntries();
        if ((search || section == MENU_APPS) && !mCatalog.snapshot().android().ready()) return List.of();
        List<StartMenuEntry> result = new ArrayList<>(search ? mHost.searchEntries(section) : mHost.entries(section));
        if (!search && section == MENU_APPS) {
            result.addAll(mHost.tools());
            return ApplicationCatalog.sortedUnique(result);
        }
        if (search) {
            java.util.Set<String> keys = new java.util.HashSet<>();
            for (StartMenuEntry entry : result) keys.add(entry.stableKey());
            for (var entry : mCatalog.profileEntries().other()) {
                if (keys.add(entry.stableKey())) result.add(entry);
            }
            if (search) for (var application : mCatalog.snapshot().termux().entries()) {
                StartMenuEntry entry = StartMenuEntry.desktopApplication(application);
                if (keys.add(entry.stableKey())) result.add(entry);
            }
            if (search) for (var application : mCatalog.snapshot().guest().entries()) {
                StartMenuEntry entry = StartMenuEntry.desktopApplication(application);
                if (keys.add(entry.stableKey())) result.add(entry);
            }
            if (search) for (var recent : RecentApplications.entries(mLaunchControls.recentScope())) {
                boolean inCatalog = !recent.sourcePath().isEmpty() && result.stream().anyMatch(entry ->
                        entry.desktopApplication != null && entry.desktopApplication.desktopFilePath.equals(recent.sourcePath()));
                boolean androidApp = recent.shortcut().defaultLaunch && result.stream().anyMatch(entry ->
                        entry.app != null && entry.app.reference != null && entry.app.reference.equals(
                                AppReference.forTarget(recent.shortcut().application, recent.shortcut().launchTarget)));
                StartMenuEntry entry = StartMenuEntry.recent(recent, mHost.apps());
                if (!inCatalog && !androidApp && keys.add(entry.stableKey())) result.add(entry);
            }
            return ApplicationCatalog.sortedUnique(result);
        }
        return result;
    }

    private void updateLaunchOptions() {
        if (mLaunchOptions == null) return;
        // A non-default choice stays visible as an accent icon.
        mLaunchOptions.setImageDrawable(UiAppearance.symbol(mActivity, R.drawable.ic_display,
                mLaunchControls.customized() ? UiColor.ACCENT : UiColor.TEXT));
        final String description = mActivity.getString(R.string.start_launch_options) + ": "
                + mLaunchControls.summary();
        mLaunchOptions.setContentDescription(description);
        mLaunchOptions.setTooltipText(description);
    }

    private void destinationChanged() {
        updateLaunchOptions();
        mPage = 0;
        mSearchSelection = 0;
        updateSearch();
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
                && (next.android().ready() || (previous.android().loading() == next.android().loading()
                        && previous.android().error().equals(next.android().error())))) {
            return;
        }
        updateSearch();
        renderBody();
    }

    /** Desktop Start discards its query when it closes, so it opens again like a launcher. */
    void clearSearch() {
        if (mSearch != null && mSearch.length() > 0) mSearch.setText("");
    }

    void pause() {
        if (!mPrepared) return;
        mPrepared = false;
        mCatalog.unsubscribe(mCatalogListener);
        RecentApplications.unsubscribe(mRecentChanged);
        mLaunchControls.dismiss();
        mSearch.setShowSoftInputOnFocus(false);
        mSearchController.pause();
    }

    void release() {
        AppearanceStore.unlisten(mAppearanceChanged);
        mReleased = true;
        mPrepared = false;
        mCatalog.unsubscribe(mCatalogListener);
        RecentApplications.unsubscribe(mRecentChanged);
        mLaunchControls.dismiss();
        mSearchController.close();
        mEntriesView = null;
        mVisibleRows = List.of();
    }

    private void appearanceChanged() {
        final var next = AppearanceStore.current(mActivity).composition().start();
        if (next.equals(mAppearance)) return;
        mAppearance = next;
        if (mPrepared) {
            boolean focused = mSearch.hasFocus();
            int selection = mSearch.getSelectionStart();
            render();
            if (focused) { mSearch.requestFocus(); mSearch.setSelection(Math.max(0, Math.min(selection, mSearch.length()))); }
        }
    }

    StartDisplaySelector.Target destination() { return mLaunchControls.target(); }
    DesktopLaunchPresentation presentation() { return mLaunchControls.presentation(); }

    void focusSearch() {
        if (!mFocusable || mMode == MENU_CAPTURE || mSearch == null) {
            return;
        }
        mSearch.requestFocus();
        mSearch.setSelection(mSearch.length());
    }

    /** One recycled line of the sectioned Start body. */
    private interface Row { String key(); }
    private record HeaderRow(StartSections.Group group) implements Row {
        public String key() { return "section|" + group.key(); }
    }
    private record TilesRow(List<StartMenuEntry> entries) implements Row {
        public String key() { return entries.get(0).stableKey(); }
    }
    private record MessageRow(String text) implements Row {
        public String key() { return "message|" + text; }
    }

    private void renderBody() {
        if (mBody == null) {
            return;
        }
        String anchor = null;
        int anchorOffset = 0;
        if (mEntriesView != null && mEntriesMode == mMode && mEntriesView.getChildCount() > 0
                && mAppearance.navigation() == ShellComposition.Navigation.SCROLL) {
            int first = mEntriesView.getFirstVisiblePosition();
            if (first < mVisibleRows.size()) anchor = mVisibleRows.get(first).key();
            anchorOffset = mEntriesView.getChildAt(0).getTop();
        }
        mEntriesView = null;
        mBody.removeAllViews();

        final var androidApps = mCatalog.snapshot().android();
        if (mMode != MENU_RUNNING && !androidApps.ready()) {
            final TextView status = new TextView(mActivity);
            status.setText(androidApps.error().isEmpty()
                    ? mActivity.getString(R.string.apps_loading) : androidApps.error());
            UiAppearance.text(status, UiColor.MUTED);
            status.setTextSize(14);
            status.setGravity(Gravity.CENTER);
            mBody.addView(status, new LinearLayout.LayoutParams(-1, 0, 1));
            mHost.automation().register(status, "start.catalog", "status", status.getText().toString());
            return;
        }

        if (!mSearchQuery.trim().isEmpty()) {
            renderSearchResults();
            return;
        }

        final boolean list = mAppearance.presentation() == ShellComposition.Presentation.LIST;
        final int columns = list ? 1 : getColumnCount();
        final List<Row> rows = mMode == MENU_RUNNING ? runningRows(columns) : sectionRows(columns, list);
        if (rows.isEmpty()) {
            final TextView empty = new TextView(mActivity);
            empty.setText(mMode == MENU_RUNNING && !mHost.runningAppsError().isEmpty()
                    ? mHost.runningAppsError() : mActivity.getString(R.string.status_no_apps));
            UiAppearance.text(empty, UiColor.MUTED);
            empty.setTextSize(14);
            empty.setGravity(Gravity.CENTER);
            mBody.addView(empty, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
            return;
        }
        final boolean pages = mAppearance.navigation() == ShellComposition.Navigation.PAGES;
        final List<Integer> starts = pages ? pageStarts(rows) : List.of(0);
        final int pageCount = starts.size();
        mPage = Math.max(0, Math.min(mPage, pageCount - 1));
        final ListView view = new ListView(mActivity) {
            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                super.onLayout(changed, left, top, right, bottom);
                updateEntryCapacity(this);
            }
        };
        view.setItemsCanFocus(true);
        view.setDivider(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        view.setDividerHeight(dp(mAppearance.gapDp()));
        view.setSelector(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        view.setVerticalScrollBarEnabled(!pages);
        final int start = starts.get(mPage);
        final int end = mPage + 1 < pageCount ? starts.get(mPage + 1) : rows.size();
        final List<Row> visible = List.copyOf(rows.subList(start, end));
        mVisibleRows = visible; mEntriesMode = mMode; mEntriesView = view;
        view.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return visible.size(); }
            @Override public Object getItem(int position) { return visible.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public int getViewTypeCount() { return 3; }
            @Override public int getItemViewType(int position) {
                final Row row = visible.get(position);
                return row instanceof HeaderRow ? 0 : row instanceof TilesRow ? 1 : 2;
            }
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int position) { return false; }
            @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
                final Row row = visible.get(position);
                if (row instanceof HeaderRow header) return createSectionHeader(header.group(), recycled);
                if (row instanceof TilesRow tiles) return createTilesRow(tiles, columns, list, recycled);
                return createMessage(((MessageRow) row).text(), recycled);
            }
        });
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        params.setMargins(0, dp(8), 0, dp(4));
        mBody.addView(view, params);
        if (pages) addPager(pageCount);
        if (anchor != null) {
            final int position = anchorIndex(visible, anchor);
            if (position >= 0) restoreEntryAnchor(view, position, anchorOffset);
        }
    }

    private List<Integer> pageStarts(List<Row> rows) {
        // Until the first layout measures them, rows are estimated from the configured icon size.
        final int tile = mTileHeight > 0 ? mTileHeight : dp(StartMenuLayout.rowHeight(mAppearance.iconSizeDp()));
        final int header = mHeaderHeight > 0 ? mHeaderHeight : tile;
        final int viewport = mViewportHeight > 0 ? mViewportHeight : tile * getRowCount();
        final int[] heights = new int[rows.size()];
        final boolean[] headers = new boolean[rows.size()];
        for (int index = 0; index < heights.length; index++) {
            headers[index] = rows.get(index) instanceof HeaderRow;
            heights[index] = rows.get(index) instanceof TilesRow ? tile : header;
        }
        return StartMenuLayout.pageStarts(heights, headers, viewport, dp(mAppearance.gapDp()));
    }

    private List<Row> runningRows(int columns) {
        final List<Row> rows = new ArrayList<>();
        addTileRows(rows, entries(MENU_RUNNING, false), columns);
        return rows;
    }

    private List<Row> sectionRows(int columns, boolean list) {
        final RecentLaunchScope scope = mLaunchControls.recentScope();
        final List<StartMenuEntry> recent = recentEntries();
        final List<StartSections.Group> groups = StartSections.group(mAppearance.sections(),
                recent.subList(0, Math.min(recent.size(), list ? RECENT_LIST_ROWS : columns)),
                entries(MENU_APPS, false), BuildConfig.APPLICATION_ID);
        final List<Row> rows = new ArrayList<>();
        final String recentError = RecentApplications.error(scope);
        if (!recentError.isEmpty() && mAppearance.sections().contains(ShellComposition.Section.RECENT)) {
            rows.add(new HeaderRow(new StartSections.Group("recent", StartSections.Source.RECENT, null, List.of())));
            rows.add(new MessageRow(recentError));
        }
        for (StartSections.Group group : groups) {
            rows.add(new HeaderRow(group));
            addTileRows(rows, group.entries(), columns);
        }
        return rows;
    }

    private static void addTileRows(List<Row> rows, List<StartMenuEntry> entries, int columns) {
        for (int index = 0; index < entries.size(); index += columns) {
            rows.add(new TilesRow(List.copyOf(entries.subList(index, Math.min(entries.size(), index + columns)))));
        }
    }

    /** A row keeps its position when it, or the tile row holding its first entry, is still present. */
    private static int anchorIndex(List<Row> rows, String key) {
        for (int index = 0; index < rows.size(); index++) {
            final Row row = rows.get(index);
            if (row.key().equals(key)) return index;
            if (row instanceof TilesRow tiles && tiles.entries().stream().anyMatch(entry -> entry.stableKey().equals(key))) {
                return index;
            }
        }
        return -1;
    }

    private int sectionTitle(StartSections.Source source) {
        return switch (source) {
            case RECENT -> R.string.section_recent;
            case ANDROID -> R.string.start_section_android;
            case MAGICDESK -> R.string.start_section_magicdesk;
            case TERMUX -> R.string.start_section_termux;
            case LINUX -> R.string.start_section_linux;
            case SHORTCUTS -> R.string.start_section_shortcuts;
        };
    }

    private View createSectionHeader(StartSections.Group group, View recycled) {
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(6), 0, 0);
        final TextView title = new TextView(mActivity);
        title.setText(group.title() != null ? group.title() : mActivity.getString(sectionTitle(group.source())));
        UiAppearance.text(title, UiColor.MUTED);
        title.setTextSize(12);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (group.source() == StartSections.Source.RECENT) {
            final var clear = searchButton(R.drawable.ic_file_delete, R.string.action_clear_recent,
                    "start.recent.clear", this::confirmClearRecent);
            header.addView(clear, new LinearLayout.LayoutParams(dp(32), dp(32)));
        }
        mHost.automation().register(header, "start.section." + group.key(), "section", title.getText().toString());
        return header;
    }

    private View createMessage(String text, View recycled) {
        final TextView message = recycled instanceof TextView view ? view : new TextView(mActivity);
        message.setText(text);
        UiAppearance.text(message, UiColor.MUTED);
        message.setTextSize(13);
        message.setPadding(dp(4), dp(4), dp(4), dp(4));
        return message;
    }

    private View createTilesRow(TilesRow row, int columns, boolean list, View recycled) {
        final LinearLayout line;
        if (recycled instanceof LinearLayout existing && Integer.valueOf(columns).equals(existing.getTag())) {
            line = existing;
        } else {
            line = new LinearLayout(mActivity);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setTag(columns);
            final int gap = dp(mAppearance.gapDp());
            for (int column = 0; column < columns; column++) {
                final var params = new LinearLayout.LayoutParams(0,
                        list ? dp(StartMenuLayout.rowHeight(mAppearance.iconSizeDp())) : -2, 1);
                if (column > 0) params.leftMargin = gap;
                line.addView(new View(mActivity), params);
            }
        }
        for (int column = 0; column < columns; column++) {
            final View current = line.getChildAt(column);
            if (column >= row.entries().size()) {
                current.setVisibility(View.INVISIBLE);
                continue;
            }
            final StartMenuEntry entry = row.entries().get(column);
            final View bound = list ? createSearchRow(entry, false, current) : createAppTile(entry, current);
            bound.setVisibility(View.VISIBLE);
            if (bound != current) {
                final var params = current.getLayoutParams();
                line.removeViewAt(column);
                line.addView(bound, column, params);
            }
        }
        return line;
    }

    private void restoreEntryAnchor(ListView grid, int position, int offset) {
        // The list resolves its row heights during layout, before restoring the position.
        grid.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                grid.removeOnLayoutChangeListener(this);
                if (grid != mEntriesView || mReleased || position >= grid.getCount()) return;
                // In touch mode the list keeps no selected item, and a LAYOUT_SPECIFIC pass then asks the
                // adapter for position -1. Restore the scroll position without selecting in that case.
                if (grid.isInTouchMode()) grid.smoothScrollToPositionFromTop(position, offset, 0);
                else grid.setSelectionFromTop(position, offset);
            }
        });
    }

    private void updateEntryCapacity(ListView view) {
        if (view != mEntriesView || view.getWidth() <= 0 || view.getHeight() <= 0) return;
        View tiles = null;
        int header = mHeaderHeight;
        for (int index = 0; index < view.getChildCount(); index++) {
            final View child = view.getChildAt(index);
            if (child.getTag() instanceof Integer) { if (tiles == null) tiles = child; }
            else if (view.getFirstVisiblePosition() + index < mVisibleRows.size()
                    && mVisibleRows.get(view.getFirstVisiblePosition() + index) instanceof HeaderRow) {
                header = child.getMeasuredHeight();
            }
        }
        boolean list = mAppearance.presentation() == ShellComposition.Presentation.LIST;
        int gap = dp(mAppearance.gapDp());
        int width = view.getWidth() - view.getPaddingLeft() - view.getPaddingRight();
        int columns = list ? 1 : StartMenuLayout.columns(width, dp(mAppearance.tileWidthDp()), dp(mAppearance.iconSizeDp() + 20), gap);
        // A page without tiles still measures its viewport and headers; tiles keep their last height.
        int tile = tiles == null ? mTileHeight : tiles.getMeasuredHeight();
        int rows = tile > 0 ? StartMenuLayout.rows(view.getHeight(), tile, gap) : mRows;
        int viewport = view.getHeight() - view.getPaddingTop() - view.getPaddingBottom();
        // Heights only matter for page capacity; a scrolling list re-renders only for new columns.
        boolean heights = viewport != mViewportHeight || tile != mTileHeight || header != mHeaderHeight;
        boolean pages = mAppearance.navigation() == ShellComposition.Navigation.PAGES;
        mViewportHeight = viewport; mTileHeight = tile; mHeaderHeight = header;
        if (columns == mColumns && rows == mRows && !(pages && heights)) return;
        mColumns = columns; mRows = rows;
        // Layout completion, not a timed settling delay; detached/replaced views discard the update.
        view.post(() -> { if (view == mEntriesView && view.isAttachedToWindow()) renderBody(); });
    }

    private Button createTab(final int textResId, final int mode) {
        final Button button = mUi.actionButton(
                textResId,
                mMode == mode
                        ? UiColor.ACCENT
                        : UiColor.SURFACE);
        UiAppearance.component(button, ShellControls.Role.TAB);
        button.setSelected(mMode == mode);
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
            if (!mFocusable) {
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

    private void addCapture() {
        final LinearLayout capture = new LinearLayout(mActivity);
        capture.setOrientation(LinearLayout.VERTICAL);
        final ImageButton back = mUi.menuIconButton(R.drawable.ic_chevron_left, R.string.action_back);
        back.setOnClickListener(view -> showSection(MENU_APPS));
        mHost.automation().register(back, "start.capture.back", "button", mActivity.getString(R.string.action_back));
        capture.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        mHost.populateCapture(capture, dp(10));

        final ScrollView scroll = new ScrollView(mActivity);
        scroll.setFillViewport(true);
        scroll.addView(capture, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        mContent.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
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
        views.name().setText(entry.label);
        if (views.detail() != null) views.detail().setText(entry.detail);
        bindIcon(views.icon(), entry);
        view.setSelected(selected);
        view.setContentDescription(entry.label + ", " + entry.detail);
        view.setOnClickListener(v -> openSearchResult(entry));
        mHost.clearAppContext(view);
        view.setOnLongClickListener(null); view.setOnContextClickListener(null);
        bindContextMenu(view, entry);
        mHost.automation().register(view, "start.app." + DesktopAutomationUiRegistry.identitySegment(entry.stableKey()),
                "application", entry.label, entry.app == null ? "" : entry.app.packageName, entry.task == null ? -1 : entry.task.taskId);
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
            if (BuiltInDesktopAppCatalog.diagnosticsTarget().equals(target)) {
                return R.drawable.ic_file_properties;
            }
            if (BuiltInDesktopAppCatalog.activityExplorerTarget().equals(target)) {
                return R.drawable.ic_search;
            }
            return R.drawable.ic_settings;
        }
        if (result.action == StartMenuEntry.Action.SCREENSHOT
                || result.action == StartMenuEntry.Action.CAPTURE_SETTINGS) {
            return R.drawable.ic_camera;
        }
        if (result.action == StartMenuEntry.Action.TERMUX_CONSOLE) {
            return R.drawable.ic_file_console;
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
                    final boolean export = application.shortcut.hasExecLaunch() && !application.desktopFilePath.isBlank();
                    final var menu = new ApplicationContextMenu(mActivity, anchor, entry.label,
                            application.shortcut.hasExecLaunch(), mHost.automation());
                    StartLaunchControls.addMenuItems(menu, destination(), presentation(),
                            (target, selected) -> mHost.open(entry, target, selected));
                    if (application.guestLaunch != null || entry.recent != null && GuestSessionPreferences.guestPath(application.desktopFilePath))
                        menu.add(R.string.guest_session_options, () -> GuestSessionPreferences.show(mActivity,
                                application.shortcut.name, application.shortcut.execBackend, application.desktopFilePath));
                    if (scale) menu.add(R.string.app_presentation_scale,
                            () -> GraphicalScaleDialog.show(mActivity, application.shortcut,
                                    application.desktopFilePath,
                                    entry.recent == null ? null : entry.recent.termuxPackage()));
                    if (export) menu.add(R.string.launcher_export_title,
                            () -> LauncherExportActivity.open(mActivity, application,
                                    entry.recent == null ? null : entry.recent.termuxPackage()));
                    final RecentApplicationStore.Entry recipe = hostedRecipe(entry);
                    if (recipe != null) mHost.taskbarPin(menu, recipe);
                    if (removeRecent != null) menu.add(R.string.action_remove_recent, removeRecent);
                    if (application.desktopFile != null) mHost.fileActions(menu, application.desktopFile);
                    if (userShortcut) menu.add(R.string.action_delete_shortcut,
                            () -> TermuxShortcutDialog.confirmDelete(mActivity, entry));
                    menu.show();
                    return true;
                });
                view.setOnContextClickListener(View::performLongClick);
            }
        }
    }

    /** The recipe that starts a hosted graphical application entry, as its launch records it. */
    private RecentApplicationStore.Entry hostedRecipe(final StartMenuEntry entry) {
        final var application = entry.desktopApplication;
        if (application == null || !application.shortcut.hasExecLaunch()
                || application.shortcut.graphics == null || application.shortcut.terminal) {
            return null;
        }
        if (entry.recent != null) return entry.recent;
        try {
            return RecentApplications.describe(mActivity, application.configured(mActivity),
                    application.desktopFilePath);
        } catch (IllegalArgumentException invalid) {
            return null;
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
        return switch (mode) {
            case MENU_RUNNING -> "running";
            case MENU_APPS -> "apps";
            case MENU_CAPTURE -> "capture";
            default -> Integer.toString(mode);
        };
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

    private int getRowCount() {
        return mRows;
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
