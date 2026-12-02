package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Graphical front end for the bundled install_linux.sh; the recipe remains the only installer. */
public final class LinuxInstallActivity extends Activity implements LinuxInstallOperation.Listener {
    private static final int STEP_DISTRIBUTION = 0, STEP_DESKTOP = 1, STEP_SETTINGS = 2, STEP_SUMMARY = 3;
    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("debian", "Debian"), Map.entry("ubuntu", "Ubuntu"), Map.entry("ubuntu-26.04", "Ubuntu"),
            Map.entry("alpine", "Alpine Linux"), Map.entry("fedora", "Fedora"), Map.entry("arch", "Arch Linux ARM"),
            Map.entry("opensuse", "openSUSE"), Map.entry("openkylin", "openKylin"), Map.entry("deepin", "deepin"),
            Map.entry("manjaro", "Manjaro ARM"), Map.entry("void", "Void Linux"), Map.entry("armtix", "Armtix"),
            Map.entry("nixos", "NixOS"), Map.entry("steamos", "SteamOS"));

    private final ExecutorService mWorker = Executors.newSingleThreadExecutor(r -> new Thread(r, "LinuxInstallCatalog"));
    private DesktopUiFactory mUi;
    private LinearLayout mRoot;
    private LinearLayout mContent;
    private LinearLayout mFooter;
    private LinuxInstallCatalog.Catalog mCatalog;
    private LinuxInstallOperation mObserved;
    private int mStep;
    private DesktopExecBackend mBackend = DesktopExecBackend.APP;
    private LinuxInstallCatalog.Distribution mDistribution;
    private String mGui;
    private String mName = "";
    private String mGpu = "keep";
    private String mFonts = "basic";
    private String mProtocol = "both";
    private String mUser = "";
    private String mPackages = "";
    private boolean mAdvanced;
    private boolean mLogVisible;

    static Intent createIntent(Context context) { return new Intent(context, LinuxInstallActivity.class); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        BuiltInWindowRegistry.register(this);
        DesktopTaskDescription.apply(this, R.string.linux_install_title, R.drawable.ic_linux_install);
        mUi = new DesktopUiFactory(this);
        mRoot = UiToolLayout.page(this, UiColor.BACKGROUND, true, 16, 12);
        mContent = UiToolLayout.column(this);
        mRoot.addView(UiToolLayout.scroll(mContent, 760), new LinearLayout.LayoutParams(-1, 0, 1));
        mFooter = new LinearLayout(this);
        mFooter.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        mFooter.setPadding(0, mUi.dp(8), 0, 0);
        mRoot.addView(new UiContentColumn(mFooter, 760), new LinearLayout.LayoutParams(-1, -2));
        setContentView(mRoot);
        if (LinuxInstallOperation.current() != null) {
            observe(LinuxInstallOperation.current());
        } else {
            loadCatalog();
        }
    }

    @Override protected void onDestroy() {
        if (mObserved != null) mObserved.removeListener(this);
        mWorker.shutdownNow();
        super.onDestroy();
    }

    private void loadCatalog() {
        showMessage(getString(R.string.linux_install_loading), true);
        mWorker.execute(() -> {
            LinuxInstallCatalog.Catalog catalog = null;
            Exception failure = null;
            try { catalog = LinuxInstallCatalog.load(this); }
            catch (Exception error) { failure = error; }
            final LinuxInstallCatalog.Catalog loaded = catalog;
            final Exception error = failure;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (loaded == null) {
                    showMessage(getString(R.string.linux_install_catalog_failed, ShellAccess.usefulMessage(error)), false);
                    return;
                }
                mCatalog = loaded;
                select(loaded.find("debian") != null ? loaded.find("debian") : loaded.distributions().get(0));
                showStep(STEP_DISTRIBUTION);
            });
        });
    }

    private void select(LinuxInstallCatalog.Distribution distribution) {
        final boolean nameFollows = mName.isEmpty() || mDistribution != null && mName.equals(mDistribution.id());
        mDistribution = distribution;
        mGui = distribution.defaultGui();
        mGpu = distribution.defaultGpu();
        mFonts = defaultFonts(distribution.defaultFonts(), getResources().getConfiguration().getLocales().get(0));
        if (nameFollows) mName = distribution.id();
    }

    /**
     * The installer maps Android's language into the guest locale; for Chinese, Japanese and Korean the
     * basic fonts have no glyphs, so desktop text would render as boxes.
     */
    static String defaultFonts(String recipeDefault, java.util.Locale locale) {
        if (!"basic".equals(recipeDefault) || locale == null) return recipeDefault;
        return switch (locale.getLanguage()) {
            case "zh", "ja", "ko" -> "cjk";
            default -> recipeDefault;
        };
    }

    // ---- Wizard pages -------------------------------------------------------------------------

    private void showStep(int step) {
        mStep = step;
        mContent.removeAllViews();
        mFooter.removeAllViews();
        mContent.addView(stepIndicator(step));
        switch (step) {
            case STEP_DISTRIBUTION -> distributionPage();
            case STEP_DESKTOP -> desktopPage();
            case STEP_SETTINGS -> settingsPage();
            default -> summaryPage();
        }
        if (step > STEP_DISTRIBUTION) footerButton(R.string.linux_install_back, UiColor.TEXT, () -> showStep(step - 1));
        if (step < STEP_SUMMARY) footerButton(R.string.linux_install_next, UiColor.ACCENT, this::next);
        else footerButton(R.string.linux_install_start, UiColor.ACCENT, this::confirmStart);
    }

    private void next() {
        if (mStep == STEP_SETTINGS && !validateSettings()) return;
        showStep(mStep + 1);
    }

    private View stepIndicator(int step) {
        final TextView label = new TextView(this);
        label.setText(getString(R.string.linux_install_step, step + 1, 4));
        UiAppearance.text(label, UiColor.MUTED);
        label.setTextSize(13);
        label.setPadding(0, 0, 0, mUi.dp(4));
        return label;
    }

    private void heading(int title, int detail) {
        final TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(22);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setAccessibilityHeading(true);
        UiAppearance.text(heading, UiColor.TEXT);
        mContent.addView(heading);
        if (detail != 0) {
            final TextView text = new TextView(this);
            text.setText(detail);
            text.setTextSize(14);
            UiAppearance.text(text, UiColor.MUTED);
            text.setPadding(0, mUi.dp(4), 0, mUi.dp(12));
            mContent.addView(text);
        }
    }

    private void distributionPage() {
        heading(R.string.linux_install_choose_distribution, R.string.linux_install_choose_distribution_detail);
        sectionLabel(R.string.linux_install_executor);
        final LinearLayout executors = new LinearLayout(this);
        executors.addView(choice(getString(R.string.linux_install_executor_user), null,
                mBackend == DesktopExecBackend.APP, true, () -> { mBackend = DesktopExecBackend.APP; showStep(mStep); }),
                new LinearLayout.LayoutParams(0, -2, 1));
        final boolean shell = ShellAccess.isReady();
        final var shellChoice = choice(getString(R.string.linux_install_executor_shell),
                shell ? null : getString(R.string.linux_install_executor_shell_unavailable),
                mBackend == DesktopExecBackend.SHELL, shell, () -> { mBackend = DesktopExecBackend.SHELL; showStep(mStep); });
        final var shellParams = new LinearLayout.LayoutParams(0, -2, 1);
        shellParams.setMarginStart(mUi.dp(8));
        executors.addView(shellChoice, shellParams);
        mContent.addView(executors);
        sectionLabel(R.string.linux_install_distribution);
        for (LinuxInstallCatalog.Distribution distribution : mCatalog.distributions()) {
            mContent.addView(choice(NAMES.getOrDefault(distribution.id(), distribution.id()) + "  " + distribution.version(),
                    distributionDetail(distribution.id()), distribution == mDistribution, true,
                    () -> { select(distribution); showStep(mStep); }), cardParams());
        }
    }

    private void desktopPage() {
        heading(R.string.linux_install_choose_desktop, R.string.linux_install_choose_desktop_detail);
        for (String gui : mDistribution.gui()) {
            mContent.addView(choice(getString(guiTitle(gui)), getString(guiDetail(gui)), gui.equals(mGui), true,
                    () -> { mGui = gui; showStep(mStep); }), cardParams());
        }
    }

    private EditText mNameField, mUserField, mPackagesField;

    private void settingsPage() {
        heading(R.string.linux_install_settings, R.string.linux_install_settings_detail);
        sectionLabel(R.string.linux_install_name);
        mNameField = field(mName, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        mContent.addView(mNameField, cardParams());
        if (!mDistribution.options()) return;
        if (!mGui.equals("none")) {
            sectionLabel(R.string.linux_install_graphics);
            for (String gpu : List.of("keep", "auto", "turnip")) {
                mContent.addView(choice(getString(gpuTitle(gpu)), getString(gpuDetail(gpu)), gpu.equals(mGpu), true,
                        () -> { capture(); mGpu = gpu; showStep(mStep); }), cardParams());
            }
        }
        sectionLabel(R.string.linux_install_fonts);
        final LinearLayout fonts = new LinearLayout(this);
        fonts.addView(choice(getString(R.string.linux_install_fonts_basic), null, mFonts.equals("basic"), true,
                () -> { capture(); mFonts = "basic"; showStep(mStep); }), new LinearLayout.LayoutParams(0, -2, 1));
        final var cjkParams = new LinearLayout.LayoutParams(0, -2, 1);
        cjkParams.setMarginStart(mUi.dp(8));
        fonts.addView(choice(getString(R.string.linux_install_fonts_cjk), null, mFonts.equals("cjk"), true,
                () -> { capture(); mFonts = "cjk"; showStep(mStep); }), cjkParams);
        mContent.addView(fonts);
        final Button advanced = expander(mAdvanced ? R.string.linux_install_advanced_hide
                : R.string.linux_install_advanced_show, mAdvanced);
        advanced.setOnClickListener(view -> { capture(); mAdvanced = !mAdvanced; showStep(mStep); });
        final var advancedParams = cardParams();
        advancedParams.topMargin = mUi.dp(12);
        mContent.addView(advanced, advancedParams);
        if (!mAdvanced) return;
        sectionLabel(R.string.linux_install_user);
        mUserField = field(mUser, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        mUserField.setHint(R.string.linux_install_user_hint);
        mContent.addView(mUserField, cardParams());
        sectionLabel(R.string.linux_install_packages);
        mPackagesField = field(mPackages, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        mPackagesField.setHint(R.string.linux_install_packages_hint);
        mContent.addView(mPackagesField, cardParams());
        if (!mGui.equals("none")) {
            sectionLabel(R.string.linux_install_protocol);
            for (String protocol : List.of("both", "x11", "wayland")) {
                mContent.addView(choice(getString(protocolTitle(protocol)), null, protocol.equals(mProtocol), true,
                        () -> { capture(); mProtocol = protocol; showStep(mStep); }), cardParams());
            }
        }
    }

    private void capture() {
        if (mNameField != null) mName = mNameField.getText().toString().trim();
        if (mUserField != null && mUserField.isAttachedToWindow()) mUser = mUserField.getText().toString().trim();
        if (mPackagesField != null && mPackagesField.isAttachedToWindow()) {
            mPackages = mPackagesField.getText().toString().trim();
        }
    }

    private boolean validateSettings() {
        capture();
        if (!LinuxInstallCatalog.validName(mName)) {
            mNameField.setError(getString(R.string.linux_install_name_invalid));
            return false;
        }
        if (!LinuxInstallCatalog.validUser(mUser)) {
            if (mUserField != null) mUserField.setError(getString(R.string.linux_install_user_invalid));
            return false;
        }
        if (!LinuxInstallCatalog.validPackages(mPackages)) {
            if (mPackagesField != null) mPackagesField.setError(getString(R.string.linux_install_packages_invalid));
            return false;
        }
        return true;
    }

    private void summaryPage() {
        heading(R.string.linux_install_summary, R.string.linux_install_summary_detail);
        summaryRow(R.string.linux_install_distribution,
                NAMES.getOrDefault(mDistribution.id(), mDistribution.id()) + " " + mDistribution.version());
        summaryRow(R.string.linux_install_desktop, getString(guiTitle(mGui)));
        summaryRow(R.string.linux_install_name, mName);
        summaryRow(R.string.linux_install_executor, getString(mBackend == DesktopExecBackend.SHELL
                ? R.string.linux_install_executor_shell : R.string.linux_install_executor_user));
        if (mDistribution.options() && !mGui.equals("none")) summaryRow(R.string.linux_install_graphics, getString(gpuTitle(mGpu)));
        if (mDistribution.options()) summaryRow(R.string.linux_install_fonts, getString(mFonts.equals("cjk")
                ? R.string.linux_install_fonts_cjk : R.string.linux_install_fonts_basic));
        if (!mUser.isEmpty()) summaryRow(R.string.linux_install_user, mUser);
        if (!mPackages.isEmpty()) summaryRow(R.string.linux_install_packages, mPackages);
        final TextView note = new TextView(this);
        note.setText(R.string.linux_install_summary_note);
        note.setTextSize(13);
        UiAppearance.text(note, UiColor.MUTED);
        note.setPadding(0, mUi.dp(16), 0, 0);
        mContent.addView(note);
    }

    /** Arguments for a new installation, or for continuing one whose environment already exists. */
    List<String> arguments(boolean resume) {
        final var arguments = new ArrayList<String>();
        if (!resume) { arguments.add("--distro"); arguments.add(mDistribution.id()); }
        arguments.add("--name"); arguments.add(mName);
        if (resume) arguments.add("--resume");
        arguments.add("--gui"); arguments.add(mGui);
        // A new environment follows Android's time zone (the image default is UTC); resume keeps
        // whatever the user has since configured inside Linux.
        if (!resume) { arguments.add("--timezone"); arguments.add("system"); }
        if (mDistribution.options()) {
            if (!mGui.equals("none")) { arguments.add("--gpu"); arguments.add(mGpu); arguments.add("--protocol"); arguments.add(mProtocol); }
            arguments.add("--fonts"); arguments.add(mFonts);
            if (!mUser.isEmpty()) { arguments.add("--create-user"); arguments.add(mUser); }
            for (String name : mPackages.isEmpty() ? new String[0] : mPackages.split(" +")) {
                arguments.add("--package"); arguments.add(name);
            }
        }
        return arguments;
    }

    private void confirmStart() {
        showMessage(getString(R.string.linux_install_checking), true);
        GuestEnvironmentCatalog.load(this, mBackend, (entries, error) -> runOnUiThread(() -> {
            if (isDestroyed()) return;
            final boolean exists = entries.stream().anyMatch(entry -> entry.name().equals(mName));
            if (!exists) { start(false); return; }
            showStep(STEP_SUMMARY);
            UiDialogs.builder(this).setTitle(R.string.linux_install_exists_title)
                    .setMessage(getString(R.string.linux_install_exists, mName))
                    .setPositiveButton(R.string.linux_install_continue_existing, (dialog, which) -> start(true))
                    .setNegativeButton(R.string.action_close, null).show();
        }));
    }

    private void start(boolean resume) {
        try {
            observe(LinuxInstallOperation.start(new CommandExecution(this, mBackend), mName, arguments(resume)));
        } catch (RuntimeException error) {
            showStep(STEP_SUMMARY);
            UiDialogs.builder(this).setMessage(ShellAccess.usefulMessage(error))
                    .setPositiveButton(R.string.action_close, null).show();
        }
    }

    // ---- Progress -----------------------------------------------------------------------------

    private void observe(LinuxInstallOperation operation) {
        if (mObserved != null) mObserved.removeListener(this);
        mObserved = operation;
        operation.addListener(this);
        changed(operation);
    }

    @Override public void changed(LinuxInstallOperation operation) {
        if (operation != mObserved || isDestroyed()) return;
        mContent.removeAllViews();
        mFooter.removeAllViews();
        final var state = operation.state();
        final TextView title = new TextView(this);
        title.setText(getString(switch (state) {
            case RUNNING -> R.string.linux_install_running;
            case COMPLETED -> R.string.linux_install_done;
            case CANCELLED -> R.string.linux_install_cancelled;
            case FAILED -> R.string.linux_install_failed;
        }, operation.name));
        title.setTextSize(22);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        UiAppearance.text(title, state == LinuxInstallOperation.State.FAILED ? UiColor.DANGER : UiColor.TEXT);
        mContent.addView(title);
        final TextView detail = new TextView(this);
        detail.setTextSize(14);
        UiAppearance.text(detail, UiColor.MUTED);
        detail.setPadding(0, mUi.dp(4), 0, mUi.dp(12));
        detail.setText(switch (state) {
            case RUNNING -> getString(R.string.linux_install_running_detail);
            case COMPLETED -> getString(R.string.linux_install_done_detail);
            case CANCELLED -> getString(R.string.linux_install_cancelled_detail);
            case FAILED -> operation.error().isEmpty()
                    ? getString(R.string.linux_install_failed_detail, stageTitle(operation.failedStage()))
                    : operation.error();
        });
        mContent.addView(detail);
        final List<String> seen = operation.stages();
        for (String stage : seen) {
            final boolean current = state == LinuxInstallOperation.State.RUNNING && stage.equals(operation.currentStage());
            final boolean failed = state == LinuxInstallOperation.State.FAILED && stage.equals(operation.failedStage());
            mContent.addView(stageRow(stageTitle(stage), current, failed));
            final long[] download = operation.download();
            if (current && stage.equals("download") && download != null && download[1] > 0) {
                final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                bar.setMax(1000);
                bar.setProgress((int) (download[0] * 1000 / download[1]));
                UiAppearance.progress(bar, UiColor.ACCENT);
                final var params = new LinearLayout.LayoutParams(-1, -2);
                params.setMargins(mUi.dp(32), 0, 0, mUi.dp(4));
                mContent.addView(bar, params);
            }
        }
        final Button log = expander(mLogVisible ? R.string.linux_install_log_hide : R.string.linux_install_log_show,
                mLogVisible);
        log.setOnClickListener(view -> { mLogVisible = !mLogVisible; changed(operation); });
        final var logParams = cardParams();
        logParams.topMargin = mUi.dp(12);
        mContent.addView(log, logParams);
        if (mLogVisible) mContent.addView(logView(operation.log()));
        if (state == LinuxInstallOperation.State.RUNNING) {
            footerButton(R.string.linux_install_cancel, UiColor.DANGER, () -> UiDialogs.builder(this)
                    .setMessage(R.string.linux_install_cancel_confirm)
                    .setPositiveButton(R.string.linux_install_cancel, (dialog, which) -> operation.cancel())
                    .setNegativeButton(R.string.action_close, null).show());
            footerButton(R.string.linux_install_hide, UiColor.TEXT, this::finish);
            return;
        }
        if (state != LinuxInstallOperation.State.COMPLETED) {
            footerButton(R.string.linux_install_retry, UiColor.ACCENT, () -> retry(operation));
        }
        footerButton(R.string.linux_install_new, UiColor.TEXT, () -> { mObserved.removeListener(this); mObserved = null; loadCatalog(); });
        footerButton(R.string.action_close, UiColor.TEXT, this::finish);
    }

    /** A retained environment continues with --resume; otherwise the same request starts again. */
    private void retry(LinuxInstallOperation operation) {
        final var arguments = new ArrayList<>(operation.arguments);
        if (operation.retained() && !arguments.contains("--resume")) {
            final int distro = arguments.indexOf("--distro");
            if (distro >= 0) { arguments.remove(distro + 1); arguments.remove(distro); }
            arguments.add("--resume");
        }
        try {
            observe(LinuxInstallOperation.start(new CommandExecution(this, operation.backend), operation.name, arguments));
        } catch (RuntimeException error) {
            UiDialogs.builder(this).setMessage(ShellAccess.usefulMessage(error))
                    .setPositiveButton(R.string.action_close, null).show();
        }
    }

    private View stageRow(String title, boolean current, boolean failed) {
        final LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, mUi.dp(6), 0, mUi.dp(6));
        final int size = mUi.dp(20);
        if (current) {
            final ProgressBar spinner = new ProgressBar(this);
            spinner.setIndeterminate(true);
            UiAppearance.progress(spinner, UiColor.ACCENT);
            row.addView(spinner, new LinearLayout.LayoutParams(size, size));
        } else {
            final ImageView icon = new ImageView(this);
            UiAppearance.icon(icon, failed ? R.drawable.ic_close : R.drawable.ic_check,
                    failed ? UiColor.DANGER : UiColor.SUCCESS);
            row.addView(icon, new LinearLayout.LayoutParams(size, size));
        }
        final TextView label = new TextView(this);
        label.setText(title);
        label.setTextSize(15);
        UiAppearance.text(label, current ? UiColor.TEXT : failed ? UiColor.DANGER : UiColor.MUTED);
        label.setPadding(mUi.dp(12), 0, 0, 0);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    private View logView(String text) {
        final TextView log = new TextView(this);
        log.setText(text.isEmpty() ? getString(R.string.linux_install_log_empty) : text);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(11);
        log.setTextIsSelectable(true);
        UiAppearance.text(log, UiColor.TEXT);
        log.setPadding(mUi.dp(12), mUi.dp(10), mUi.dp(12), mUi.dp(10));
        log.setBackground(mUi.rounded(UiColor.SURFACE_LOW, mUi.dp(8), UiColor.OUTLINE));
        final ScrollView scroll = new ScrollView(this);
        scroll.addView(log);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        final var params = new LinearLayout.LayoutParams(-1, mUi.dp(320));
        params.topMargin = mUi.dp(8);
        scroll.setLayoutParams(params);
        return scroll;
    }

    // ---- Small building blocks ----------------------------------------------------------------

    private void showMessage(String message, boolean progress) {
        mContent.removeAllViews();
        mFooter.removeAllViews();
        final LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, mUi.dp(24), 0, 0);
        if (progress) {
            final ProgressBar spinner = new ProgressBar(this);
            UiAppearance.progress(spinner, UiColor.ACCENT);
            row.addView(spinner, new LinearLayout.LayoutParams(mUi.dp(24), mUi.dp(24)));
        }
        final TextView text = new TextView(this);
        text.setText(message);
        text.setTextSize(15);
        UiAppearance.text(text, progress ? UiColor.TEXT : UiColor.DANGER);
        text.setPadding(progress ? mUi.dp(12) : 0, 0, 0, 0);
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        mContent.addView(row);
        if (!progress) footerButton(R.string.action_close, UiColor.TEXT, this::finish);
    }

    private void sectionLabel(int text) {
        final TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setAccessibilityHeading(true);
        UiAppearance.text(label, UiColor.MUTED);
        label.setPadding(0, mUi.dp(16), 0, mUi.dp(6));
        mContent.addView(label);
    }

    private void summaryRow(int label, String value) {
        final LinearLayout row = new LinearLayout(this);
        row.setPadding(0, mUi.dp(8), 0, mUi.dp(8));
        final TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(14);
        UiAppearance.text(name, UiColor.MUTED);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 2));
        final TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(14);
        UiAppearance.text(text, UiColor.TEXT);
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 3));
        mContent.addView(row);
    }

    /** A selectable card; the selected one carries the checked state and the theme's selection paint. */
    private View choice(String title, String detail, boolean selected, boolean enabled, Runnable action) {
        final LinearLayout card = UiToolLayout.column(this);
        card.setPadding(mUi.dp(14), mUi.dp(12), mUi.dp(14), mUi.dp(12));
        card.setMinimumHeight(mUi.dp(52));
        card.setGravity(Gravity.CENTER_VERTICAL);
        UiAppearance.component(card, ShellControls.Role.SETTINGS_ROW);
        card.setSelected(selected);
        card.setEnabled(enabled);
        card.setClickable(enabled);
        card.setFocusable(enabled);
        if (enabled) card.setOnClickListener(view -> action.run());
        card.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setCheckable(true);
                info.setChecked(selected);
            }
        });
        final TextView name = new TextView(this);
        name.setText(title);
        name.setTextSize(15);
        name.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        name.setDuplicateParentStateEnabled(true);
        UiAppearance.text(name, enabled ? selected ? UiColor.ACCENT : UiColor.TEXT : UiColor.MUTED);
        card.addView(name);
        if (detail != null) {
            final TextView text = new TextView(this);
            text.setText(detail);
            text.setTextSize(13);
            text.setDuplicateParentStateEnabled(true);
            UiAppearance.text(text, UiColor.MUTED);
            text.setPadding(0, mUi.dp(2), 0, 0);
            card.addView(text);
        }
        return card;
    }

    private EditText field(String value, int type) {
        final EditText field = new EditText(this);
        field.setText(value);
        field.setSingleLine(true);
        field.setInputType(type);
        field.setTextSize(15);
        UiAppearance.text(field, UiColor.TEXT);
        UiAppearance.hint(field, UiColor.MUTED);
        UiAppearance.component(field, ShellControls.Role.SEARCH_FIELD);
        field.setPadding(mUi.dp(14), mUi.dp(10), mUi.dp(14), mUi.dp(10));
        return field;
    }

    /** An accent text toggle with a chevron that points to the collapsed content. */
    private Button expander(int text, boolean expanded) {
        final Button button = mUi.menuItem(text, UiColor.ACCENT);
        UiAppearance.text(button, UiColor.ACCENT);
        UiAppearance.compound(button, UiColor.ACCENT);
        final var chevron = getDrawable(expanded ? R.drawable.ic_arrow_up : R.drawable.ic_arrow_down).mutate();
        chevron.setBounds(0, 0, mUi.dp(18), mUi.dp(18));
        button.setCompoundDrawablesRelative(null, null, chevron, null);
        button.setCompoundDrawablePadding(mUi.dp(6));
        return button;
    }

    private void footerButton(int text, UiColor color, Runnable action) {
        // The step's main action is filled; secondary actions keep the theme's outlined style.
        final Button button = color == UiColor.ACCENT ? mUi.primaryButton(text) : mUi.actionButton(text, color);
        button.setOnClickListener(view -> action.run());
        final var params = new LinearLayout.LayoutParams(-2, mUi.dp(44));
        params.setMarginStart(mUi.dp(8));
        button.setPadding(mUi.dp(18), 0, mUi.dp(18), 0);
        mFooter.addView(button, params);
    }

    private LinearLayout.LayoutParams cardParams() {
        final var params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = mUi.dp(6);
        return params;
    }

    private String distributionDetail(String id) {
        return getString(switch (id) {
            case "debian" -> R.string.linux_install_distro_debian;
            case "ubuntu" -> R.string.linux_install_distro_ubuntu;
            case "ubuntu-26.04" -> R.string.linux_install_distro_ubuntu_next;
            case "alpine" -> R.string.linux_install_distro_alpine;
            case "fedora" -> R.string.linux_install_distro_fedora;
            case "nixos" -> R.string.linux_install_distro_nixos;
            case "steamos" -> R.string.linux_install_distro_steamos;
            case "arch", "manjaro", "void", "armtix", "opensuse" -> R.string.linux_install_distro_rolling;
            default -> R.string.linux_install_distro_other;
        });
    }

    private static int guiTitle(String gui) {
        return switch (gui) {
            case "apps" -> R.string.linux_install_gui_apps;
            case "xfce" -> R.string.linux_install_gui_xfce;
            case "plasma" -> R.string.linux_install_gui_plasma;
            case "weston" -> R.string.linux_install_gui_weston;
            case "gnome" -> R.string.linux_install_gui_gnome;
            default -> R.string.linux_install_gui_none;
        };
    }

    private static int guiDetail(String gui) {
        return switch (gui) {
            case "apps" -> R.string.linux_install_gui_apps_detail;
            case "xfce" -> R.string.linux_install_gui_xfce_detail;
            case "plasma" -> R.string.linux_install_gui_plasma_detail;
            case "weston" -> R.string.linux_install_gui_weston_detail;
            case "gnome" -> R.string.linux_install_gui_gnome_detail;
            default -> R.string.linux_install_gui_none_detail;
        };
    }

    private static int gpuTitle(String gpu) {
        return switch (gpu) {
            case "auto" -> R.string.linux_install_gpu_auto;
            case "turnip" -> R.string.linux_install_gpu_turnip;
            default -> R.string.linux_install_gpu_software;
        };
    }

    private static int gpuDetail(String gpu) {
        return switch (gpu) {
            case "auto" -> R.string.linux_install_gpu_auto_detail;
            case "turnip" -> R.string.linux_install_gpu_turnip_detail;
            default -> R.string.linux_install_gpu_software_detail;
        };
    }

    private static int protocolTitle(String protocol) {
        return switch (protocol) {
            case "x11" -> R.string.linux_install_protocol_x11;
            case "wayland" -> R.string.linux_install_protocol_wayland;
            default -> R.string.linux_install_protocol_both;
        };
    }

    private String stageTitle(String stage) {
        return getString(switch (stage) {
            case "probe" -> R.string.linux_install_stage_probe;
            case "helper" -> R.string.linux_install_stage_helper;
            case "checksum" -> R.string.linux_install_stage_checksum;
            case "download" -> R.string.linux_install_stage_download;
            case "convert" -> R.string.linux_install_stage_convert;
            case "image" -> R.string.linux_install_stage_image;
            case "dns" -> R.string.linux_install_stage_dns;
            case "activate" -> R.string.linux_install_stage_activate;
            case "validate" -> R.string.linux_install_stage_validate;
            case "packages" -> R.string.linux_install_stage_packages;
            case "steam" -> R.string.linux_install_stage_steam;
            case "build-dependencies" -> R.string.linux_install_stage_build_dependencies;
            case "build" -> R.string.linux_install_stage_build;
            case "complete" -> R.string.linux_install_stage_complete;
            default -> R.string.linux_install_stage_preparing;
        });
    }
}
