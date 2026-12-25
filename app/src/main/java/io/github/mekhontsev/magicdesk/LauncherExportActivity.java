package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

/** User-confirmed export/install UI. Generation survives rotation, never retaining an Activity. */
public final class LauncherExportActivity extends Activity {
    private static final int INSTALL_PERMISSION = 1, INSTALL = 2, REMOVE = 3;
    private Model model;
    private AlertDialog dialog;
    private AlertDialog uninstallWarning;
    private int pendingRequest;
    private Integer returnedResult;
    private android.widget.CheckBox network;
    private android.widget.Button processWarning;
    private boolean processLimitOn;

    static void chooseCapsule(Activity activity) {
        var context=activity.getApplicationContext();
        LauncherExports.IO.execute(() -> {
            try {
                var entries=LauncherExports.store(context).read().stream()
                        .filter(entry -> GuestApplicationExports.capsule(context,entry))
                        .sorted(java.util.Comparator.comparing(LauncherExportStore.Entry::label,String.CASE_INSENSITIVE_ORDER))
                        .toList();
                var intents=new java.util.ArrayList<Intent>();
                for (var entry : entries) intents.add(new Intent(context,LauncherExportActivity.class)
                        .putExtra("target",entry.target().json().toString()).putExtra("capsule",entry.id()));
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    var picker=UiDialogs.builder(activity).setTitle(R.string.capsule_list)
                            .setPositiveButton(R.string.capsule_create,(d,i) -> nameCapsule(activity))
                            .setNegativeButton(android.R.string.cancel,null);
                    if (entries.isEmpty()) picker.setMessage(R.string.capsule_list_empty);
                    else picker.setItems(entries.stream().map(e -> e.label()+" ("+
                            (e.target().capsuleType()==CapsuleType.NATIVE ? "Native" : "Linux")+")\n"+e.packageName(context.getPackageName()))
                            .toArray(String[]::new), (d,i) -> activity.startActivity(intents.get(i)));
                    picker.show();
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> android.widget.Toast.makeText(context,ShellAccess.usefulMessage(error),
                        android.widget.Toast.LENGTH_LONG).show());
            }
        });
    }

    private static void nameCapsule(Activity activity) {
        var input = new android.widget.EditText(activity);
        input.setHint(R.string.command_app_name);
        input.setSingleLine();
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});
        var prompt=UiDialogs.builder(activity).setTitle(R.string.capsule_create).setView(input)
                .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).show();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                var target=LauncherTarget.nativeCapsule(input.getText().toString(),AppProfile.current(activity).serialNumber);
                activity.startActivity(new Intent(activity,LauncherExportActivity.class)
                        .putExtra("target",target.json().toString()));
                prompt.dismiss();
            } catch (IllegalArgumentException invalid) { input.setError(activity.getString(R.string.command_app_name)); }
            catch (org.json.JSONException error) { input.setError(error.getMessage()); }
        });
    }

    static void openEnvironment(Activity activity,GuestEnvironmentCatalog.Entry entry) {
        try {
            var target=GuestApplicationExports.capture(activity,entry);
            activity.startActivity(new Intent(activity,LauncherExportActivity.class).putExtra("target",target.json().toString()),
                    android.app.ActivityOptions.makeBasic().setLaunchDisplayId(activity.getDisplay().getDisplayId()).toBundle());
        } catch (Exception error) {
            UiDialogs.builder(activity).setTitle(R.string.guest_install_application).setMessage(ShellAccess.usefulMessage(error))
                    .setPositiveButton(android.R.string.ok,null).show();
        }
    }

    static void open(Activity activity, DesktopApplicationRepository.Entry entry, String termuxPackage) {
        try {
            var target = LauncherEntries.capture(activity, entry, termuxPackage);
            activity.startActivity(new Intent(activity, LauncherExportActivity.class).putExtra("target", target.json().toString()),
                    android.app.ActivityOptions.makeBasic().setLaunchDisplayId(activity.getDisplay().getDisplayId()).toBundle());
        } catch (Exception error) {
            UiDialogs.builder(activity).setTitle(R.string.launcher_export_title)
                    .setMessage(activity.getString(R.string.launcher_export_failed, ShellAccess.usefulMessage(error)))
                    .setPositiveButton(android.R.string.ok, null).show();
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            model = (Model) getLastNonConfigurationInstance();
            if (model == null) {
                model = new Model(getApplicationContext(), LauncherTarget.parse(
                        new org.json.JSONObject(getIntent().getStringExtra("target"))));
                model.updateId = state == null ? getIntent().getStringExtra("capsule") : state.getString("capsule");
            }
            if (state != null) {
                pendingRequest = state.getInt("request");
                if (state.containsKey("result")) returnedResult = state.getInt("result");
                if (state.containsKey("network") && !model.started) {
                    model.network=state.getBoolean("network");
                    model.confirmed=state.getBoolean("confirmed");
                }
                if (model.uri == null && state.getString("uri") != null) {
                    model.uri = Uri.parse(state.getString("uri"));
                    model.id = state.getString("id");
                    if (state.getString("archive")!=null) model.archive=Uri.parse(state.getString("archive"));
                }
            }
            model.changed = this::render;
            var builder = UiDialogs.builder(this).setTitle(model.target.capsuleType()==CapsuleType.NATIVE ? R.string.capsule_create
                    : model.environment() ? R.string.guest_install_application : R.string.launcher_export_title)
                    .setMessage(preparingMessage())
                    .setPositiveButton(R.string.launcher_export_install, null)
                    .setNeutralButton(model.environment() ? R.string.capsule_uninstall : R.string.launcher_export_remove, null)
                    .setNegativeButton(android.R.string.cancel, (ignored, which) -> finish());
            if (model.environment()) {
                network=new android.widget.CheckBox(this);
                network.setText(io.github.mekhontsev.magicdesk.connections.R.string.net_apk_permission);
                network.setOnCheckedChangeListener((v,checked) -> { if (model.choosing) model.network=checked; });
                var options = new android.widget.LinearLayout(this);
                options.setOrientation(android.widget.LinearLayout.VERTICAL);
                options.addView(network);
                processWarning = new DesktopUiFactory(this).menuItem(R.string.child_process_warning, UiColor.ATTENTION);
                processWarning.setSingleLine(false);
                processWarning.setEllipsize(null);
                processWarning.setMinHeight(UiToolLayout.dp(this, 48));
                processWarning.setOnClickListener(v -> IntegrationStatusDialogs.showProcessLimit(this));
                options.addView(processWarning);
                builder.setView(options);
            }
            dialog=builder.create();
            dialog.setOnCancelListener(ignored -> finish());
            dialog.setOnShowListener(ignored -> {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                    if (model.choosing) {
                        model.choosing=false; model.confirmed=true; render(); model.prepare();
                    } else install();
                });
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> confirmRemoval());
                render();
            });
            dialog.show();
            if (state != null && state.getString("removing") != null) model.forget(state.getString("removing"));
            else model.prepare();
        } catch (Exception error) {
            android.widget.Toast.makeText(this, getString(R.string.launcher_export_failed, ShellAccess.usefulMessage(error)),
                    android.widget.Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override public Object onRetainNonConfigurationInstance() { return model; }
    @Override protected void onResume() {
        super.onResume();
        if (processWarning != null) {
            processLimitOn = Boolean.FALSE.equals(SystemChildProcessSetting.disabledOrUnknown(this));
            render();
        }
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("request", pendingRequest);
        if (model!=null) state.putString("capsule",model.updateId);
        if (returnedResult != null) state.putInt("result", returnedResult);
        if (model != null && model.removing != null) state.putString("removing", model.removing);
        if (model!=null && model.network!=null) {
            state.putBoolean("network",model.network); state.putBoolean("confirmed",model.confirmed);
        }
        if (model != null && model.uri != null) { state.putString("uri", model.uri.toString()); state.putString("id", model.id); }
        if (model!=null && model.archive!=null) state.putString("archive",model.archive.toString());
    }
    @Override protected void onDestroy() {
        if (model != null) {
            model.changed = null;
            if (isFinishing()) model.close();
        }
        if (uninstallWarning != null) uninstallWarning.dismiss();
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }

    private void render() {
        if (dialog == null || !dialog.isShowing() || isFinishing() || isDestroyed()) return;
        if (model.forgotten) { finish(); return; }
        if (deliverResult()) return;
        boolean idle = pendingRequest == 0 && model.removing == null;
        boolean ready = model.entry != null && model.uri != null && model.error == null;
        boolean installed = model.entry != null && LauncherExports.installed(this, model.entry);
        if (model.updateId!=null) dialog.setTitle(R.string.capsule_update);
        dialog.setMessage(model.error != null ? getString(R.string.launcher_export_failed, ShellAccess.usefulMessage(model.error))
                : model.choosing ? (model.updateId==null ? "" : getString(R.string.capsule_update_data,model.entry.label())+"\n\n")
                        + getString(io.github.mekhontsev.magicdesk.connections.R.string.net_apk_choice)
                : !ready ? getString(preparingMessage()) : model.entry.label());
        if (network!=null) {
            network.setVisibility(model.choosing ? android.view.View.VISIBLE : android.view.View.GONE);
            processWarning.setVisibility(model.choosing && processLimitOn ? android.view.View.VISIBLE : android.view.View.GONE);
            if (model.choosing) network.setChecked(Boolean.TRUE.equals(model.network));
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(idle && (ready || model.choosing));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText(model.choosing ? io.github.mekhontsev.magicdesk.connections.R.string.net_prepare
                : installed
                ? R.string.launcher_export_update : R.string.launcher_export_install);
        boolean removable = model.environment() ? installed : model.entry != null;
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(removable ? android.view.View.VISIBLE : android.view.View.GONE);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(idle && model.entry != null
                && (model.choosing || ready || model.error != null));
    }

    private int preparingMessage() {
        return model.environment() ? R.string.capsule_preparing : R.string.launcher_export_preparing;
    }

    private void confirmRemoval() {
        if (!model.environment()) { remove(); return; }
        uninstallWarning = UiDialogs.builder(this).setTitle(R.string.capsule_uninstall)
                .setMessage(getString(R.string.capsule_uninstall_data, model.entry.label()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.capsule_uninstall, (d, w) -> remove()).show();
    }

    private void install() {
        if (pendingRequest != 0 || model.removing != null || model.uri == null || model.entry == null) return;
        try {
            boolean installed=LauncherExports.installed(this, model.entry);
            if (model.environment() && installed!=(model.updateId!=null))
                throw new SecurityException("The capsule installation changed. Select it again.");
            if (installed && !LauncherExports.signedByUs(this, model.entry))
                throw new SecurityException("An installed package has a different signing identity");
            if (!getPackageManager().canRequestPackageInstalls()) {
                pendingRequest = INSTALL_PERMISSION;
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())), INSTALL_PERMISSION);
            } else {
                pendingRequest = INSTALL;
                // Public installer UI owns approval and cancellation; no shell install or silent fallback.
                var intent = new Intent(Intent.ACTION_INSTALL_PACKAGE).setData(model.uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_RETURN_RESULT, true);
                intent.setClipData(android.content.ClipData.newRawUri("launcher", model.uri));
                startActivityForResult(intent, INSTALL);
                model.unclaimed = null; // Android now owns the read grant; keep the files available.
            }
            render();
        } catch (RuntimeException error) { pendingRequest = 0; model.error = error; render(); }
    }

    private void remove() {
        if (pendingRequest != 0 || model.removing != null || model.entry == null) return;
        if (!LauncherExports.installed(this, model.entry)) { forget(); return; }
        try {
            if (!LauncherExports.signedByUs(this, model.entry))
                throw new SecurityException("An installed package has a different signing identity");
            pendingRequest = REMOVE;
            startActivityForResult(new Intent(Intent.ACTION_UNINSTALL_PACKAGE,
                    Uri.parse("package:" + model.entry.packageName(getPackageName())))
                    .putExtra(Intent.EXTRA_RETURN_RESULT, true), REMOVE);
            render();
        } catch (RuntimeException error) { pendingRequest = 0; model.error = error; render(); }
    }

    private void forget() {
        model.forget(model.entry.id());
        render();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 0 || request != pendingRequest || returnedResult != null) return;
        returnedResult = result;
        render();
    }

    private boolean deliverResult() {
        if (returnedResult == null) return false;
        // Android can deliver before the private export record has been revalidated after process death.
        if (model.error == null && (model.entry == null || pendingRequest != REMOVE && model.uri == null)) return false;
        final int request = pendingRequest, result = returnedResult;
        pendingRequest = 0;
        returnedResult = null;
        if (model.entry == null || request != REMOVE && model.error != null) return false;
        if (request == INSTALL_PERMISSION && getPackageManager().canRequestPackageInstalls()) { install(); return true; }
        if (request == REMOVE && !LauncherExports.installed(this, model.entry)) { forget(); return true; }
        if (request == INSTALL && result == RESULT_OK) {
            if (!LauncherExports.signedByUs(this, model.entry)) {
                model.error = new SecurityException("Installed launcher signature could not be confirmed");
                return false;
            }
            if (model.environment()) {
                Intent open=new Intent(Intent.ACTION_MAIN).setComponent(new android.content.ComponentName(
                        model.entry.packageName(getPackageName()),"io.github.mekhontsev.magicdesk.guestapp.EnvironmentActivity"));
                if (model.archive!=null) {
                    open.setData(model.archive).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    open.setClipData(android.content.ClipData.newRawUri("Linux backup",model.archive));
                }
                try { startActivity(open); }
                catch (RuntimeException error) { model.error=error; return false; }
            }
            finish(); return true;
        }
        if (request == INSTALL && result != RESULT_CANCELED && result != RESULT_OK)
            model.error = new IllegalStateException(getString(R.string.launcher_export_install_failed));
        return false;
    }

    private static final class Model {
        final android.content.Context context;
        final LauncherTarget target;
        final Handler main = new Handler(Looper.getMainLooper());
        final OperationResources resources = new OperationResources();
        Runnable changed;
        LauncherExportStore.Entry entry;
        Uri uri;
        Uri archive;
        String id;
        String updateId;
        Throwable error;
        boolean started;
        Boolean network;
        boolean choosing,confirmed;
        String removing;
        boolean forgotten;
        LauncherExports.Prepared unclaimed;
        Model(android.content.Context context, LauncherTarget target) { this.context = context; this.target = target; }
        boolean environment() { return target.capsule(); }

        void forget(String exportId) {
            if (removing != null || forgotten) return;
            removing = exportId;
            LauncherExports.IO.execute(() -> {
                try {
                    LauncherExports.store(context).remove(exportId);
                    main.post(() -> { forgotten = true; notifyChanged(); });
                } catch (Exception failure) {
                    main.post(() -> { removing = null; error = failure; notifyChanged(); });
                }
            });
        }

        void prepare() {
            if (started || choosing || removing != null || forgotten || resources.isClosed()) return;
            started = true;
            LauncherExports.IO.execute(() -> {
                try {
                    if (uri != null && id != null) {
                        var previous = LauncherExports.store(context).get(id);
                        if (!previous.target().equals(target)) throw new SecurityException("Launcher source changed");
                        main.post(() -> { entry = previous; notifyChanged(); });
                        return;
                    }
                    var store = LauncherExports.store(context);
                    var previous = updateId==null ? store.read().stream()
                            .filter(export -> export.target().equals(target)).findFirst().orElse(null) : store.get(updateId);
                    if (updateId!=null && (!previous.target().equals(target) || !GuestApplicationExports.capsule(context,previous)))
                        throw new SecurityException("The selected capsule is no longer available");
                    if (environment() && !confirmed) {
                        boolean update=previous!=null && LauncherExports.installed(context,previous);
                        if (update && !GuestApplicationExports.capsule(context,previous))
                            throw new SecurityException("Installed package has a different signing identity");
                        boolean allowed=!update
                                || context.getPackageManager().checkPermission(android.Manifest.permission.INTERNET,
                                    previous.packageName(context.getPackageName()))==android.content.pm.PackageManager.PERMISSION_GRANTED;
                        main.post(() -> {
                            if (network==null) network=allowed;
                            if (update) updateId=previous.id();
                            entry=previous; started=false; choosing=true; notifyChanged();
                        });
                        return;
                    }
                    if (previous != null) main.post(() -> { entry = previous; notifyChanged(); });
                    if (environment()) {
                        var prepared=updateId==null
                                ? GuestApplicationExports.prepare(context,target,resources,Boolean.TRUE.equals(network))
                                : GuestApplicationExports.update(context,previous,resources,Boolean.TRUE.equals(network));
                        prepared(prepared);
                        return;
                    }
                    var shortcut = LauncherEntries.resolve(context, target);
                    main.post(() -> requestArtwork(shortcut));
                } catch (Exception failure) { failed(failure); }
            });
        }

        void requestArtwork(DesktopApplicationShortcut shortcut) {
            if (resources.isClosed()) return;
            var slot = resources.reserve();
            try {
                var release = ApplicationIcons.get(context).request(ApplicationIcons.key(shortcut, target.termuxPackage()), icon -> {
                    slot.close();
                    if (!resources.isClosed()) LauncherExports.IO.execute(() -> packageApk(shortcut, icon));
                });
                slot.attach(release::run);
            } catch (RuntimeException error) { slot.close(); failed(error); }
        }

        void packageApk(DesktopApplicationShortcut shortcut, Bitmap artwork) {
            try {
                if (resources.isClosed()) return;
                LauncherEntries.requireIdentity(context, target);
                byte[] png = LauncherExportIcon.encode(artwork, canvas -> {
                    canvas.drawColor(0xffeeeeee);
                    var icon = context.getDrawable(R.drawable.ic_file_console).mutate();
                    icon.setTint(0xff303030); icon.setBounds(24, 24, 168, 168); icon.draw(canvas);
                });
                var identity = LauncherSigningIdentity.load();
                var export = LauncherExports.store(context).put(target, shortcut.name, identity.fingerprint());
                byte[] unsigned;
                try (var template = context.getAssets().open("launcher/template.apk")) {
                    unsigned = LauncherApk.assemble(template, context.getPackageName(), export.packageName(context.getPackageName()),
                            shortcut.name, png);
                }
                if (resources.isClosed()) return;
                byte[] signed = LauncherApk.sign(unsigned, identity.key(), identity.certificate());
                var content = GeneratedContentProvider.export(context, "Linux-launcher.apk", out -> out.write(signed));
                prepared(new LauncherExports.Prepared(export, content, null));
            } catch (Exception failure) { failed(failure); }
        }

        void prepared(LauncherExports.Prepared value) {
            main.post(() -> {
                if (resources.isClosed()) { value.discardAsync(); return; }
                unclaimed = value;
                entry = value.entry(); id = entry.id(); uri = value.apk().uri();
                archive = value.archive() == null ? null : value.archive().uri();
                notifyChanged();
            });
        }

        void close() {
            try { resources.close(); }
            finally {
                if (unclaimed != null) { unclaimed.discardAsync(); unclaimed = null; }
            }
        }

        void failed(Throwable failure) { main.post(() -> { error = failure; notifyChanged(); }); }
        void notifyChanged() { if (changed != null) changed.run(); }
    }
}
