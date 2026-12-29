package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.RelativeSizeSpan;
import android.view.View;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Set;

/** View-local display selection; commands capture its identity without claiming input. */
final class DisplayTableView {
    interface Actions {
        void startDesktop(DesktopDisplayInfo display, DesktopEngine engine, boolean portable);
        void closeDesktop(DesktopEngine.Live desktop);
        void controlDisplay(DesktopDisplayInfo display);
        void openApplications(DesktopDisplayInfo display);
        void openIndependentApplications(DesktopDisplayInfo display);
        void openOutputSettings(DesktopDisplayInfo display);
        void createDisplay(VirtualDisplaySpec spec, boolean preview);
        void removeDisplay(DesktopDisplayInfo display);
    }

    private final Activity mActivity;
    private final DesktopUiFactory mUi;
    private final Actions mActions;
    private final LinearLayout mRoot;
    private final RadioGroup mRows, mEngines;
    private final LinearLayout mCommands;
    private final DisplayCreationDialog mCreationDialog;
    private final Button mStart, mClose, mApps, mIndependent, mInput, mOutput, mRemove;
    private final Button mShowDisplay, mStopShowing, mPortable;
    private DesktopDisplayInfo[] mDisplays = new DesktopDisplayInfo[0];
    private DesktopDisplayInfo mSelectedDisplay;
    private Set<Integer> mDesktops = Set.of();
    private boolean mShellReady, mBusy, mOutputAvailable, mRendering;
    private boolean mStartShowsDesktop, mInputActive;

    DisplayTableView(Activity activity, DesktopUiFactory ui, Actions actions, LinearLayout parent) {
        mActivity = activity;
        mUi = ui;
        mActions = actions;
        mRoot = new LinearLayout(activity);
        mRoot.setOrientation(LinearLayout.VERTICAL);
        mRoot.setVisibility(View.GONE);
        parent.addView(mRoot, new LinearLayout.LayoutParams(-1, -2));
        mCreationDialog = new DisplayCreationDialog(activity, ui, actions);
        mRows = new RadioGroup(activity);
        mRows.setOrientation(LinearLayout.VERTICAL);
        final GradientDrawable divider = mUi.rounded(UiColor.MUTED, 0, UiColor.TRANSPARENT);
        divider.setSize(1, dp(1));
        mRows.setDividerDrawable(divider);
        mRows.setShowDividers(LinearLayout.SHOW_DIVIDER_BEGINNING | LinearLayout.SHOW_DIVIDER_MIDDLE);
        mRows.setOnCheckedChangeListener((group, checkedId) -> selectDisplay(checkedId));
        mRoot.addView(mRows, new LinearLayout.LayoutParams(-1, -2));
        mCommands = new LinearLayout(activity);
        mCommands.setOrientation(LinearLayout.VERTICAL);
        mRoot.addView(mCommands, new LinearLayout.LayoutParams(-1, -2));
        separator(mCommands);
        mEngines = new RadioGroup(activity);
        mEngines.setOrientation(LinearLayout.HORIZONTAL);
        mEngines.setBackground(mUi.rounded(UiColor.SURFACE_LOW, 8, UiColor.TRANSPARENT));
        for (var engine : DesktopEngine.values()) {
            var choice = new RadioButton(activity);
            choice.setId(View.generateViewId());
            choice.setTag(engine);
            choice.setBackground(null);
            choice.setText(engine.label);
            choice.setTextSize(14);
            choice.setButtonDrawable((android.graphics.drawable.Drawable) null);
            choice.setGravity(android.view.Gravity.CENTER);
            choice.setOnClickListener(v -> {
                engine.remember(activity, mSelectedDisplay);
                renderCommands(mSelectedDisplay, mDesktops, mShellReady, mBusy, mOutputAvailable);
            });
            var params = new RadioGroup.LayoutParams(0, dp(44), 1);
            params.setMargins(dp(3), dp(3), dp(3), dp(3));
            mEngines.addView(choice, params);
        }
        mCommands.addView(mEngines, new LinearLayout.LayoutParams(-1, -2));
        final GridLayout commands = new GridLayout(mActivity);
        commands.setColumnCount(2);
        mStart = button(commands, R.drawable.ic_play, R.string.display_start);
        mPortable = button(commands, R.drawable.ic_file_new_window, R.string.display_start_portable);
        mApps = button(commands, R.drawable.ic_sections, R.string.section_apps);
        mIndependent = button(commands, R.drawable.ic_history, R.string.display_independent_apps);
        mShowDisplay = button(commands, R.drawable.ic_eye, R.string.display_show_another);
        mStopShowing = button(commands, R.drawable.ic_close, R.string.display_stop_showing);
        mInput = button(commands, R.drawable.ic_touchpad, R.string.display_control);
        mOutput = button(commands, R.drawable.ic_show_desktop, R.string.external_display_resolution);
        mClose = button(commands, R.drawable.ic_close, R.string.action_close_desktop);
        mRemove = button(commands, R.drawable.ic_file_delete, R.string.display_remove);
        mCommands.addView(commands, new LinearLayout.LayoutParams(-1, -2));
        separator(mCommands);
    }

    void render(DesktopDisplayInfo[] displays, Set<Integer> desktops, boolean shellReady,
            boolean busy, boolean outputAvailable, TaskRepository.Snapshot tasks) {
        mDesktops = desktops;
        mShellReady = shellReady;
        mBusy = busy;
        mOutputAvailable = outputAvailable;
        mRoot.setVisibility(displays.length > 0 ? View.VISIBLE : View.GONE);
        final DesktopDisplayInfo[] next = orderedDisplays(displays);
        final DesktopDisplayInfo added = newlyAvailableDisplay(mDisplays, next);
        mDisplays = next;
        // A portable source is an implementation detail of the selected output, not a new destination.
        final boolean selectAdded = added != null && !(added.owned && mSelectedDisplay != null
                && (DesktopPresentationLauncher.startingFor(mSelectedDisplay)
                        || DisplayPresentations.forSource(added.id) != null));
        mSelectedDisplay = selectAdded ? added : selectedDisplay(mDisplays,
                mSelectedDisplay == null ? null : mSelectedDisplay.uniqueId, mActivity.getDisplay().getDisplayId());
        mRendering = true;
        try {
            reconcileRows();
            int checkedId = View.NO_ID;
            for (int index = 0; index < mDisplays.length; ++index) {
                final DesktopDisplayInfo display = mDisplays[index];
                final RadioButton row = (RadioButton) mRows.getChildAt(index);
                final CharSequence label = rowLabel(display, desktops, tasks);
                if (!TextUtils.equals(row.getText(), label)) { row.setText(label); }
                if (display == mSelectedDisplay) { checkedId = row.getId(); }
            }
            mRows.check(checkedId);
        } finally {
            mRendering = false;
        }
        renderCommands(mSelectedDisplay, desktops, shellReady, busy, outputAvailable);
    }

    private void selectDisplay(int checkedId) {
        if (mRendering) { return; }
        final View row = mRows.findViewById(checkedId);
        if (row == null) { return; }
        mSelectedDisplay = (DesktopDisplayInfo) row.getTag();
        renderCommands(mSelectedDisplay, mDesktops, mShellReady, mBusy, mOutputAvailable);
    }

    void showCreationDialog() {
        mCreationDialog.show(mSelectedDisplay);
    }

    private void reconcileRows() {
        // Catalogs stay in descending ID order, so surviving rows never need detaching.
        for (int index = mRows.getChildCount() - 1; index >= 0; --index) {
            final DesktopDisplayInfo old = (DesktopDisplayInfo) mRows.getChildAt(index).getTag();
            if (Arrays.stream(mDisplays).noneMatch(display -> sameDisplay(old, display))) {
                mRows.removeViewAt(index);
            }
        }
        for (int index = 0; index < mDisplays.length; ++index) {
            final DesktopDisplayInfo display = mDisplays[index];
            RadioButton row = (RadioButton) mRows.getChildAt(index);
            if (row == null || !sameDisplay((DesktopDisplayInfo) row.getTag(), display)) {
                row = createRow();
                mRows.addView(row, index, new RadioGroup.LayoutParams(-1, -2));
            }
            row.setTag(display);
        }
    }

    private RadioButton createRow() {
        final RadioButton row = new RadioButton(mActivity);
        row.setId(View.generateViewId());
        row.setTextSize(14);
        UiAppearance.text(row, UiColor.TEXT);
        UiAppearance.button(row, UiColor.ACCENT);
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        row.setCompoundDrawablePadding(dp(8));
        row.setMinHeight(dp(64));
        return row;
    }

    private CharSequence rowLabel(DesktopDisplayInfo display, Set<Integer> desktops, TaskRepository.Snapshot tasks) {
        final var desktop = DesktopEngine.visible(display, desktops);
        final SpannableStringBuilder label = new SpannableStringBuilder(display.name + " [" + display.id + "]");
        final int titleEnd = label.length();
        label.append('\n').append(DesktopEngine.status(mActivity, desktop));
        label.append("  |  ").append(display.width + " x " + display.height);
        final var output = DisplayPresentations.forOutput(display.id);
        if (output != null) {
            label.append('\n').append(mActivity.getString(R.string.display_viewing,
                    output.source.name, output.source.id));
        }
        final var source = DisplayPresentations.forSource(display.id);
        if (source != null) {
            label.append('\n').append(mActivity.getString(R.string.display_presented_on,
                    source.output.name, source.output.id));
        }
        if (mShellReady) {
            final var independent = ApplicationTaskPlacement.independentSnapshot(tasks, display.id, desktops.contains(display.id));
            label.append('\n').append(independent.available
                    ? mActivity.getString(R.string.display_independent_count, independent.tasks.size())
                    : mActivity.getString(R.string.display_tasks_unknown));
        }
        if (MagicDeskRuntime.readyInputDisplayId() == display.id) {
            label.append("  |  ").append(mActivity.getString(R.string.display_input_active));
        }
        label.setSpan(new AppearanceTextSpan(mActivity, UiColor.MUTED), titleEnd, label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new RelativeSizeSpan(12f / 14f), titleEnd, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return label;
    }

    private void renderCommands(DesktopDisplayInfo display, Set<Integer> desktops,
            boolean shellReady, boolean busy, boolean outputAvailable) {
        final var desktop = DesktopEngine.visible(display, desktops);
        final boolean active = desktop != null;
        final var engine = active ? desktop.engine() : DesktopEngine.preferred(mActivity, display);
        final var source = active ? desktop.source() : display;
        final boolean enabled = display != null && shellReady && !busy;
        final boolean input = display != null && MagicDeskRuntime.readyInputDisplayId() == display.id;
        updateActionLabels(active, input);
        mEngines.setVisibility(DesktopEngine.systemAvailable() ? View.VISIBLE : View.GONE);
        for (int i = 0; i < mEngines.getChildCount(); ++i) {
            RadioButton choice = (RadioButton) mEngines.getChildAt(i);
            boolean selected = choice.getTag() == engine;
            boolean editable = display != null && !active && !busy;
            choice.setEnabled(editable || selected);
            choice.setClickable(editable);
            choice.setFocusable(editable);
            if (choice.getBackground() == null || choice.isSelected() != selected) {
                choice.setSelected(selected);
                choice.setBackground(mUi.rounded(selected ? UiColor.ACCENT_CONTAINER : UiColor.TRANSPARENT,
                        6, UiColor.TRANSPARENT));
                UiAppearance.text(choice, selected ? UiColor.ON_ACCENT_CONTAINER : UiColor.TEXT);
            }
            if (selected) mEngines.check(choice.getId());
        }
        updateButton(mStart, canStart(source, shellReady, busy,
                        engine == DesktopEngine.MAGICDESK || DesktopEngine.systemAvailable()),
                () -> mActions.startDesktop(source, engine, false));
        updateButton(mClose,
                canClose(active, shellReady, busy), () -> mActions.closeDesktop(desktop));
        updateButton(mApps, display != null && !busy,
                () -> mActions.openApplications(display));
        updateButton(mIndependent, enabled,
                () -> mActions.openIndependentApplications(display));
        final boolean inputPending = display != null && MagicDeskRuntime.inputDisplayId() == display.id
                && MagicDeskRuntime.inputTransitioning();
        updateButton(mInput, enabled && !input && !inputPending,
                () -> mActions.controlDisplay(display));
        updateButton(mOutput,
                enabled && hasOutputControls(display, outputAvailable), () -> mActions.openOutputSettings(display));
        updateButton(mRemove,
                enabled && display.canRemove(), () -> UiDialogs.builder(mActivity)
                        .setTitle(R.string.display_remove).setMessage(display.name + " [" + display.id + "]")
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.action_delete, (dialog, which) -> mActions.removeDisplay(display)).show());
        renderPresentationActions(display, enabled, active, engine);
    }

    private void renderPresentationActions(DesktopDisplayInfo display, boolean enabled, boolean active, DesktopEngine engine) {
        final DisplayPresentations.Session session = display == null ? null : DisplayPresentations.forOutput(display.id);
        updateButton(mShowDisplay,
                enabled && Arrays.stream(mDisplays).anyMatch(d -> d.id != display.id),
                () -> DisplaySourceDialog.show(mActivity, display, mDisplays));
        updateButton(mStopShowing,
                enabled && session != null, () -> DisplayPresentations.detach(session));
        updateButton(mPortable,
                enabled && !active
                        && DisplayPresentationMode.forSource(display) != DisplayPresentationMode.DIRECT,
                () -> mActions.startDesktop(display, engine, true));
    }

    private void separator(LinearLayout parent) {
        final View separator = new View(mActivity);
        UiAppearance.background(separator, UiColor.MUTED);
        parent.addView(separator, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private Button button(GridLayout toolbar, int icon, int label) {
        final Button button = mUi.controlAction(label, icon, UiColor.TEXT);
        describeButton(button);
        button.setEnabled(false);
        final GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = dp(52);
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        params.rowSpec = GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL);
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        toolbar.addView(button, params);
        return button;
    }

    private static void updateLabel(Button button, int label) {
        button.setText(label);
        describeButton(button);
    }

    private void updateActionLabels(boolean active, boolean input) {
        if (mStartShowsDesktop != active) {
            mStartShowsDesktop = active;
            mUi.setControlIcon(mStart, active ? R.drawable.ic_eye : R.drawable.ic_play);
            updateLabel(mStart, active ? R.string.display_show : R.string.display_start);
        }
        if (mInputActive != input) {
            mInputActive = input;
            updateLabel(mInput, input ? R.string.display_input_active : R.string.display_control);
        }
    }

    private static void describeButton(Button button) {
        final CharSequence label = button.getText();
        button.setContentDescription(label);
        button.setTooltipText(label);
    }

    private static void updateButton(Button button, boolean enabled, Runnable action) {
        button.setEnabled(enabled);
        button.setOnClickListener(view -> action.run());
    }

    static DesktopDisplayInfo[] orderedDisplays(DesktopDisplayInfo[] displays) {
        final DesktopDisplayInfo[] ordered = displays.clone();
        Arrays.sort(ordered, Comparator.comparingInt((DesktopDisplayInfo display) -> display.id).reversed());
        return ordered;
    }

    static DesktopDisplayInfo newlyAvailableDisplay(DesktopDisplayInfo[] previous, DesktopDisplayInfo[] current) {
        // The initial catalog establishes a baseline, not a connection event.
        if (previous.length == 0) { return null; }
        for (final DesktopDisplayInfo display : current) {
            final boolean existed = Arrays.stream(previous).anyMatch(old -> sameDisplay(old, display));
            if (!existed) { return display; }
        }
        return null;
    }

    static boolean sameDisplay(DesktopDisplayInfo first, DesktopDisplayInfo second) {
        return first.id == second.id && java.util.Objects.equals(first.uniqueId, second.uniqueId);
    }

    static DesktopDisplayInfo selectedDisplay(DesktopDisplayInfo[] displays, String uniqueId, int hostDisplayId) {
        DesktopDisplayInfo fallback = null;
        for (final DesktopDisplayInfo display : displays) {
            if (uniqueId != null && !uniqueId.isEmpty() && uniqueId.equals(display.uniqueId)) { return display; }
            if (fallback == null || (fallback.isBuiltIn()
                    && (!display.isBuiltIn() || display.id == hostDisplayId))) { fallback = display; }
        }
        return fallback;
    }

    static boolean hasOutputControls(DesktopDisplayInfo display, boolean available) {
        return available && display != null && "wired".equals(display.source);
    }

    static boolean canConfigureOutput(DesktopDisplayInfo display, boolean available,
            PlatformProjectionDriver.ModeSelection selection, Set<Integer> desktopDisplays,
            boolean shellReady, boolean busy) {
        return hasOutputControls(display, available) && shellReady && !busy && !desktopDisplays.contains(display.id)
                && selection != null && selection.configurable
                && (selection.systemDefaultAvailable || !selection.availableModes.isEmpty());
    }

    static boolean canStart(DesktopDisplayInfo display, boolean shellReady, boolean busy, boolean desktopAllowed) {
        return desktopAllowed && shellReady && !busy
                && display != null && (display.canHostDesktop || display.requiresPortableDesktop);
    }

    static boolean canClose(boolean selectedDesktopActive, boolean shellReady, boolean busy) {
        return selectedDesktopActive && shellReady && !busy;
    }

    private int dp(int value) { return mUi.dp(value); }
}
