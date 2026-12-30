package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Graphical front end for ShrootKit, which remains the only installer. It reads the catalog of the
 * latest release with {@code --list-json} and runs it with {@code --events --yes} in the selected
 * executor, the same identity and {@code ~/shrootkit} as the documented console command.
 */
public final class LinuxInstallActivity extends Activity implements LinuxInstallOperation.Listener {
    private static final int STEP_DISTRIBUTION = 0, STEP_DESKTOP = 1, STEP_SETTINGS = 2, STEP_SUMMARY = 3;
    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("debian", "Debian"), Map.entry("ubuntu", "Ubuntu"), Map.entry("ubuntu-26.04", "Ubuntu"),
            Map.entry("alpine", "Alpine Linux"), Map.entry("fedora", "Fedora"), Map.entry("arch", "Arch Linux ARM"),
            Map.entry("opensuse", "openSUSE"), Map.entry("openkylin", "openKylin"), Map.entry("deepin", "deepin"),
            Map.entry("manjaro", "Manjaro ARM"), Map.entry("void", "Void Linux"), Map.entry("armtix", "Armtix"),
            Map.entry("nixos", "NixOS"), Map.entry("steamos", "SteamOS"));

    private Closeable mLoading;
    private DesktopUiFactory mUi;
    private LinearLayout mRoot;
    private LinearLayout mContent;
    private LinearLayout mFooter;
    private LinuxInstallCatalog.Catalog mCatalog;
    private CommandExecution mExecution;
    private LinuxInstallOperation mObserved;
    private int mStep;
    private DesktopExecBackend mBackend = DesktopExecBackend.APP;
    private LinuxInstallCatalog.Distribution mDistribution;
    private String mGui;
    private String mName = "";
    private DnsPicker mDns;
    private String mGpu = "keep";
    private String mFonts = "";
    private String mProtocol = "both";
    private String mUser = "";
    private boolean mUseAccount = true;
    private String mPackages = "";
    private boolean mAdvanced;
    private boolean mLogVisible;
    private TextView mLogText;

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
        closeLoading();
        super.onDestroy();
    }

    private void closeLoading() {
        final Closeable loading = mLoading;
        mLoading = null;
        if (loading == null) return;
        try { loading.close(); } catch (IOException ignored) { }
    }

    /** Downloads the latest ShrootKit into the selected executor and reads its catalog there. */
    private void loadCatalog() {
        closeLoading();
        showMessage(getString(R.string.linux_install_loading), true);
        try {
            final CommandExecution execution = new CommandExecution(this, mBackend);
            final Closeable[] request = new Closeable[1];
            request[0] = LinuxInstallCatalog.load(this, execution, (loaded, error) -> runOnUiThread(() -> {
                if (isDestroyed() || mLoading != request[0]) return;
                mLoading = null;
                if (loaded == null) {
                    catalogFailed(error);
                    return;
                }
                mCatalog = loaded;
                mExecution = execution;
                final LinuxInstallCatalog.Distribution previous =
                        mDistribution == null ? null : loaded.find(mDistribution.id());
                select(previous != null ? previous : loaded.find("debian") != null
                        ? loaded.find("debian") : loaded.distributions().get(0));
                showStep(STEP_DISTRIBUTION);
            }));
            mLoading = request[0];
        } catch (RuntimeException error) {
            catalogFailed(error);
        }
    }

    /** The executor stays selectable, so an unavailable Shell service does not strand the wizard. */
    private void catalogFailed(Throwable error) {
        showMessage(getString(R.string.linux_install_catalog_failed, ShellAccess.usefulMessage(error)), false);
        if (mBackend != DesktopExecBackend.APP) {
            footerButton(R.string.linux_install_executor_user, UiColor.TEXT, () -> {
                mBackend = DesktopExecBackend.APP;
                loadCatalog();
            });
        }
        footerButton(R.string.linux_install_retry, UiColor.ACCENT, this::loadCatalog);
    }

    private void select(LinuxInstallCatalog.Distribution distribution) {
        final boolean nameFollows = mName.isEmpty() || mDistribution != null && mName.equals(mDistribution.id());
        mDistribution = distribution;
        mGui = distribution.defaultGui();
        mGpu = distribution.defaultGpu();
        mFonts = "";
        if (nameFollows) mName = distribution.id();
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
                mBackend == DesktopExecBackend.APP, true, () -> selectExecutor(DesktopExecBackend.APP)),
                new LinearLayout.LayoutParams(0, -2, 1));
        final boolean shell = ShellAccess.isReady();
        final var shellChoice = choice(getString(R.string.linux_install_executor_shell),
                shell ? null : getString(R.string.linux_shell_required),
                mBackend == DesktopExecBackend.SHELL, shell, () -> selectExecutor(DesktopExecBackend.SHELL));
        final var shellParams = new LinearLayout.LayoutParams(0, -2, 1);
        shellParams.setMarginStart(mUi.dp(8));
        executors.addView(shellChoice, shellParams);
        mContent.addView(executors);
        sectionLabel(R.string.linux_install_distribution);
        for (LinuxInstallCatalog.Distribution distribution : mCatalog.distributions()) {
            mContent.addView(choice(NAMES.getOrDefault(distribution.id(), distribution.id()) + "  " + distribution.version(),
                    distribution.description().isEmpty() ? null : distribution.description(),
                    distribution == mDistribution, true,
                    () -> { select(distribution); showStep(mStep); }), cardParams());
        }
    }

    /** Each executor has its own home and ShrootKit download, so its catalog is read again. */
    private void selectExecutor(DesktopExecBackend backend) {
        if (mBackend == backend) return;
        mBackend = backend;
        loadCatalog();
    }

    private void desktopPage() {
        heading(R.string.linux_install_choose_desktop, R.string.linux_install_choose_desktop_detail);
        for (String gui : mDistribution.gui()) {
            mContent.addView(choice(label(gui, guiTitle(gui)), detail(guiDetail(gui)), gui.equals(mGui), true,
                    () -> { mGui = gui; showStep(mStep); }), cardParams());
        }
    }

    private EditText mNameField, mUserField, mPackagesField;

    private void settingsPage() {
        heading(R.string.linux_install_settings, R.string.linux_install_settings_detail);
        sectionLabel(R.string.linux_install_name);
        mNameField = field(mName, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        mContent.addView(mNameField, cardParams());
        if (mDns == null) mDns = new DnsPicker("auto");
        mDns.show();
        if (!mGui.equals("none")) {
            sectionLabel(R.string.linux_install_graphics);
            for (String gpu : mCatalog.gpu()) {
                mContent.addView(choice(label(gpu, gpuTitle(gpu)), detail(gpuDetail(gpu)), gpu.equals(mGpu), true,
                        () -> { capture(); mGpu = gpu; showStep(mStep); }), cardParams());
            }
        }
        // ShrootKit's package options cover fonts, extra packages and the package cache.
        if (mDistribution.packageOptions()) fontChoices();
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
        if (mDistribution.packageOptions()) {
            sectionLabel(R.string.linux_install_packages);
            mPackagesField = field(mPackages, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            mPackagesField.setHint(R.string.linux_install_packages_hint);
            mContent.addView(mPackagesField, cardParams());
        }
        if (!mGui.equals("none")) {
            sectionLabel(R.string.linux_install_protocol);
            for (String protocol : List.of("both", "x11", "wayland")) {
                mContent.addView(choice(getString(protocolTitle(protocol)), null, protocol.equals(mProtocol), true,
                        () -> { capture(); mProtocol = protocol; showStep(mStep); }), cardParams());
            }
        }
    }

    /** The same editor is used for a new environment and a failed preflight. */
    private final class DnsPicker {
        private final Spinner mode = mUi.spinner(new String[] {getString(R.string.linux_install_dns_auto),
                getString(R.string.linux_install_dns_preserve), getString(R.string.linux_install_dns_manual)});
        private final EditText addresses = field("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);

        DnsPicker(String initial) {
            int index = switch (initial) { case "auto" -> 0; case "preserve" -> 1; default -> 2; };
            mode.setSelection(index);
            mode.setMinimumHeight(mUi.dp(48));
            addresses.setHint(R.string.linux_install_dns_hint);
            if (index == 2) addresses.setText(initial);
            addresses.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
            mode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    addresses.setVisibility(position == 2 ? View.VISIBLE : View.GONE);
                }
                @Override public void onNothingSelected(AdapterView<?> parent) { }
            });
        }

        void show() {
            sectionLabel(R.string.linux_install_dns);
            mContent.addView(mode, cardParams());
            mContent.addView(addresses, cardParams());
        }

        String policy() {
            return switch (mode.getSelectedItemPosition()) {
                case 0 -> "auto";
                case 1 -> "preserve";
                default -> GuestDnsConfiguration.manualPolicy(addresses.getText().toString());
            };
        }

        boolean validate() {
            try {
                policy();
                return true;
            } catch (IllegalArgumentException invalid) {
                addresses.setError(getString(R.string.linux_install_dns_invalid));
                addresses.requestFocus();
                return false;
            }
        }

        String summary() {
            return mode.getSelectedItemPosition() == 2 ? addresses.getText().toString().trim()
                    : mode.getSelectedItem().toString();
        }
    }

    private void fontChoices() {
        sectionLabel(R.string.linux_install_fonts);
        fontChoice("");
        for (String font : mCatalog.fonts()) fontChoice(font);
    }

    private void fontChoice(String font) {
        mContent.addView(choice(fontLabel(font), null, font.equals(mFonts), true,
                () -> { capture(); mFonts = font; showStep(mStep); }), cardParams());
    }

    private String fontLabel(String font) {
        return label(font, switch (font) {
            case "" -> R.string.start_mode_default;
            case "keep" -> R.string.settings_system_theme_unchanged;
            case "basic" -> R.string.linux_install_fonts_basic;
            case "cjk" -> R.string.linux_install_fonts_cjk;
            default -> 0;
        });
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
        if (!mDns.validate()) return false;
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
        summaryRow(R.string.linux_install_desktop, label(mGui, guiTitle(mGui)));
        summaryRow(R.string.linux_install_name, mName);
        summaryRow(R.string.linux_install_dns, mDns.summary());
        summaryRow(R.string.linux_install_executor, getString(mBackend == DesktopExecBackend.SHELL
                ? R.string.linux_install_executor_shell : R.string.linux_install_executor_user));
        if (!mGui.equals("none")) {
            summaryRow(R.string.linux_install_graphics, label(mGpu, gpuTitle(mGpu)));
            summaryRow(R.string.linux_install_protocol, getString(protocolTitle(mProtocol)));
        }
        if (mDistribution.packageOptions()) summaryRow(R.string.linux_install_fonts, fontLabel(mFonts));
        if (!mUser.isEmpty()) {
            summaryRow(R.string.linux_install_user, mUser);
            var use = new android.widget.CheckBox(this);
            use.setText(R.string.session_new_default);
            use.setChecked(mUseAccount);
            use.setOnCheckedChangeListener((button, checked) -> mUseAccount = checked);
            mContent.addView(use, cardParams());
        }
        if (mDistribution.packageOptions() && !mPackages.isEmpty()) summaryRow(R.string.linux_install_packages, mPackages);
        final TextView note = new TextView(this);
        note.setText(R.string.linux_install_summary_note);
        note.setTextSize(13);
        UiAppearance.text(note, UiColor.MUTED);
        note.setPadding(0, mUi.dp(16), 0, 0);
        mContent.addView(note);
    }

    static List<String> setupArguments(LinuxInstallCatalog.Distribution distribution,
            String gui, String gpu, String protocol, String fonts, String user, String packages) {
        final var arguments = new ArrayList<String>();
        arguments.add("--gui"); arguments.add(gui);
        if (!gui.equals("none")) {
            arguments.add("--gpu"); arguments.add(gpu);
            arguments.add("--protocol"); arguments.add(protocol);
        }
        if (!user.isEmpty()) { arguments.add("--create-user"); arguments.add(user); }
        if (distribution.packageOptions()) {
            if (!fonts.isEmpty()) { arguments.add("--fonts"); arguments.add(fonts); }
            for (String item : packages.isBlank() ? new String[0] : packages.trim().split(" +")) {
                arguments.add("--package"); arguments.add(item);
            }
        }
        return arguments;
    }

    private void confirmStart() {
        showMessage(getString(R.string.linux_install_checking), true);
        try {
            mLoading = GuestEnvironmentCatalog.load(mExecution, (entries, error) -> runOnUiThread(() -> {
                if (isDestroyed()) return;
                mLoading = null;
                if (error != null) { startFailed(error); return; }
                if (entries.stream().noneMatch(entry -> entry.name().equals(mName))) { start(false); return; }
                showStep(STEP_SUMMARY);
                UiDialogs.builder(this).setTitle(R.string.linux_install_exists_title)
                        .setMessage(getString(R.string.linux_install_exists, mName))
                        .setPositiveButton(R.string.linux_install_continue_existing, (dialog, which) -> start(true))
                        .setNegativeButton(R.string.action_close, null).show();
            }));
        } catch (RuntimeException error) { startFailed(error); }
    }

    private void startFailed(Throwable error) {
        showStep(STEP_SUMMARY);
        UiDialogs.builder(this).setMessage(ShellAccess.usefulMessage(error))
                .setPositiveButton(R.string.action_close, null).show();
    }

    private void start(boolean resume) {
        try {
            var image = resume ? null : new LinuxInstallOperation.Image(mDistribution.id(), mDns.policy());
            var setup = setupArguments(mDistribution, mGui, mGpu, mProtocol, mFonts, mUser, mPackages);
            var request = new LinuxInstallOperation.Request(mName, mUseAccount ? mUser : "", setup, image);
            observe(LinuxInstallOperation.start(getApplicationContext(), mExecution, request));
        } catch (RuntimeException error) { startFailed(error); }
    }

    // ---- Progress -----------------------------------------------------------------------------

    private void observe(LinuxInstallOperation operation) {
        if (mObserved != null) mObserved.removeListener(this);
        mObserved = operation;
        mDns = null;
        mBackend = operation.execution.backend;
        operation.addListener(this);
        changed(operation);
    }

    @Override public void logChanged(LinuxInstallOperation operation) {
        if (operation == mObserved && mLogText != null && !isDestroyed()) mLogText.setText(operation.log());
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
        }, operation.request.name()));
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
            case COMPLETED -> operation.error().isEmpty() ? getString(R.string.linux_install_done_detail)
                    : getString(R.string.linux_install_done_detail) + "\n" + operation.error();
            case CANCELLED -> getString(R.string.linux_install_cancelled_detail);
            case FAILED -> !operation.error().isEmpty() ? operation.error()
                    : operation.hasResult()
                    ? getString(R.string.linux_install_failed_detail, stageTitle(operation.failedStage()))
                    : getString(R.string.linux_install_no_result, operation.exitCode());
        });
        mContent.addView(detail);
        final List<String> seen = operation.stages();
        // A cancelled run, or one that ended without a result, did not finish its last stage.
        final String interrupted = state == LinuxInstallOperation.State.CANCELLED
                || state == LinuxInstallOperation.State.FAILED && !operation.hasResult()
                ? operation.currentStage() : "";
        for (String stage : seen) {
            final boolean current = state == LinuxInstallOperation.State.RUNNING && stage.equals(operation.currentStage());
            final boolean failed = state == LinuxInstallOperation.State.FAILED && stage.equals(operation.failedStage());
            mContent.addView(stageRow(stageTitle(stage), current, failed, stage.equals(interrupted)));
        }
        final Button log = expander(mLogVisible ? R.string.linux_install_log_hide : R.string.linux_install_log_show,
                mLogVisible);
        log.setOnClickListener(view -> { mLogVisible = !mLogVisible; changed(operation); });
        final var logParams = cardParams();
        logParams.topMargin = mUi.dp(12);
        mContent.addView(log, logParams);
        mLogText = null;
        if (mLogVisible) mContent.addView(logView(operation.log()));
        if (state == LinuxInstallOperation.State.RUNNING) {
            footerButton(R.string.linux_install_cancel, UiColor.DANGER, () -> UiDialogs.builder(this)
                    .setMessage(R.string.linux_install_cancel_confirm)
                    .setPositiveButton(R.string.linux_install_cancel, (dialog, which) -> operation.cancel())
                    .setNegativeButton(R.string.action_close, null).show());
            footerButton(R.string.linux_install_hide, UiColor.TEXT, this::finish);
            return;
        }
        var retry = operation.retryRequest();
        if (retry != null) {
            if (retry.image() != null && "preflight".equals(operation.failedStage())) {
                if (mDns == null) mDns = new DnsPicker(retry.image().dns());
                mDns.show();
            }
            footerButton(R.string.linux_install_retry, UiColor.ACCENT, () -> retry(operation, retry));
        }
        footerButton(R.string.linux_install_new, UiColor.TEXT, () -> {
            mObserved.removeListener(this);
            mObserved = null;
            mDns = null;
            loadCatalog();
        });
        footerButton(R.string.action_close, UiColor.TEXT, this::finish);
    }

    private void retry(LinuxInstallOperation operation, LinuxInstallOperation.Request request) {
        if (mDns != null && !mDns.validate()) return;
        try {
            observe(LinuxInstallOperation.start(getApplicationContext(), operation.execution,
                    mDns == null ? request : request.withDns(mDns.policy())));
        } catch (RuntimeException error) {
            UiDialogs.builder(this).setMessage(ShellAccess.usefulMessage(error))
                    .setPositiveButton(R.string.action_close, null).show();
        }
    }

    private View stageRow(String title, boolean current, boolean failed, boolean interrupted) {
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
            UiAppearance.icon(icon, failed || interrupted ? R.drawable.ic_close : R.drawable.ic_check,
                    failed ? UiColor.DANGER : interrupted ? UiColor.MUTED : UiColor.SUCCESS);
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
        mLogText = log;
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
        final Button button = mUi.actionButton(text, color);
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


    private String label(String id, int resource) { return resource == 0 ? id : getString(resource); }

    private String detail(int resource) { return resource == 0 ? null : getString(resource); }

    private static int guiTitle(String gui) {
        return switch (gui) {
            case "apps" -> R.string.linux_install_gui_apps;
            case "xfce" -> R.string.linux_install_gui_xfce;
            case "plasma" -> R.string.linux_install_gui_plasma;
            case "weston" -> R.string.linux_install_gui_weston;
            case "gnome" -> R.string.linux_install_gui_gnome;
            case "none" -> R.string.linux_install_gui_none;
            default -> 0;
        };
    }

    private static int guiDetail(String gui) {
        return switch (gui) {
            case "apps" -> R.string.linux_install_gui_apps_detail;
            case "xfce" -> R.string.linux_install_gui_xfce_detail;
            case "plasma" -> R.string.linux_install_gui_plasma_detail;
            case "weston" -> R.string.linux_install_gui_weston_detail;
            case "gnome" -> R.string.linux_install_gui_gnome_detail;
            case "none" -> R.string.linux_install_gui_none_detail;
            default -> 0;
        };
    }

    private static int gpuTitle(String gpu) {
        return switch (gpu) {
            case "auto" -> R.string.linux_install_gpu_auto;
            case "turnip" -> R.string.linux_install_gpu_turnip;
            case "panvk" -> R.string.linux_install_gpu_panvk;
            case "keep" -> R.string.settings_system_theme_unchanged;
            case "software" -> R.string.linux_install_gpu_software;
            default -> 0;
        };
    }

    private static int gpuDetail(String gpu) {
        return switch (gpu) {
            case "auto" -> R.string.linux_install_gpu_auto_detail;
            case "turnip" -> R.string.linux_install_gpu_turnip_detail;
            case "panvk" -> R.string.linux_install_gpu_panvk_detail;
            case "software" -> R.string.linux_install_gpu_software_detail;
            default -> 0;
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
        return label(stage, switch (stage) {
            case "preflight" -> R.string.linux_install_stage_preparing;
            case "probe" -> R.string.linux_install_stage_probe;
            case "source" -> R.string.linux_install_stage_source;
            case "helper" -> R.string.linux_install_stage_helper;
            case "checksum" -> R.string.linux_install_stage_checksum;
            case "download" -> R.string.linux_install_stage_download;
            case "convert" -> R.string.linux_install_stage_convert;
            case "image" -> R.string.linux_install_stage_image;
            case "activate" -> R.string.linux_install_stage_activate;
            case "validate" -> R.string.linux_install_stage_validate;
            case "packages" -> R.string.linux_install_stage_packages;
            case "steam" -> R.string.linux_install_stage_steam;
            case "build-dependencies" -> R.string.linux_install_stage_build_dependencies;
            case "build" -> R.string.linux_install_stage_build;
            case "complete" -> R.string.linux_install_stage_complete;
            default -> 0;
        });
    }
}
