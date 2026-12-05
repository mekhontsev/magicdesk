package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.view.View;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.CheckBox;
import java.util.List;

/** Dialog-scoped entry selection from the selected executor's environment catalog. */
final class LinuxEnvironmentPicker extends LinearLayout {
    private final Spinner method;
    private final LinearLayout prootFields;
    private final LinearLayout scriptFields;
    private final EditText script;
    private final TextView scriptTitle;
    private final EditText keyboard;
    private final LinearLayout keyboardFields;
    private final Spinner choices;
    private final TextView status;
    private final CheckBox magicDesk;
    private TermuxIntegration.Endpoint endpoint;
    private TermuxCommandResultReceiver.Registration request;
    private java.io.Closeable guestRequest;
    private DesktopExecBackend loadedBackend;
    private LinuxLaunchRecipe.Kind loadedKind;
    private final java.util.function.Consumer<Boolean> graphicalAvailable;
    private GuestEnvironmentCatalog.Entry preferred;
    private boolean graphical;
    private final TextView title;
    private int generation;
    private boolean active;
    private DesktopExecBackend backend = DesktopExecBackend.TERMUX;
    private List<LinuxLaunchRecipe.Kind> kinds = methods(backend, false);

    LinuxEnvironmentPicker(Context context, java.util.function.Consumer<Boolean> graphicalAvailable) {
        super(context);
        this.graphicalAvailable = graphicalAvailable;
        setVisibility(View.GONE);
        setOrientation(VERTICAL);
        TextView methodTitle = new TextView(context);
        methodTitle.setText(R.string.command_app_linux_method);
        methodTitle.setTextSize(12);
        addView(methodTitle);
        method = new Spinner(context);
        updateMethods();
        addView(method, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        prootFields = new LinearLayout(context);
        prootFields.setOrientation(VERTICAL);
        addView(prootFields);
        title = new TextView(context);
        title.setText(R.string.command_app_proot_environment);
        title.setTextSize(12);
        prootFields.addView(title);
        choices = new Spinner(context);
        choices.setContentDescription(context.getString(R.string.command_app_proot_environment));
        prootFields.addView(choices, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        status = new TextView(context);
        prootFields.addView(status);
        scriptFields = new LinearLayout(context);
        scriptFields.setOrientation(VERTICAL);
        scriptTitle = new TextView(context);
        scriptTitle.setText(R.string.command_app_linux_script);
        scriptTitle.setTextSize(12);
        scriptFields.addView(scriptTitle);
        script = new EditText(context);
        script.setSingleLine(true);
        script.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        scriptFields.addView(script, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        scriptFields.setVisibility(View.GONE);
        addView(scriptFields);
        keyboardFields = new LinearLayout(context);
        keyboardFields.setOrientation(VERTICAL);
        TextView keyboardTitle = new TextView(context);
        keyboardTitle.setText(R.string.x11_keyboard_directory);
        keyboardFields.addView(keyboardTitle);
        keyboard = new EditText(context);
        keyboard.setSingleLine(true);
        keyboardFields.addView(keyboard, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        keyboardFields.setVisibility(View.GONE);
        addView(keyboardFields);
        magicDesk = new CheckBox(context);
        magicDesk.setText(R.string.guest_command_access);
        magicDesk.setVisibility(View.GONE);
        addView(magicDesk);
        method.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                refresh();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
    }

    void preselect(GuestEnvironmentCatalog.Entry entry) {
        preferred = entry;
        configure(entry.backend(), false, false);
        method.setSelection(kinds.indexOf(LinuxLaunchRecipe.Kind.MANAGED_GUEST));
    }

    void configure(DesktopExecBackend value, boolean graphical, boolean active) {
        if (backend != value || this.graphical != graphical) {
            backend = value;
            this.graphical = graphical;
            refreshMethods();
        }
        this.active = active;
        setVisibility(active ? View.VISIBLE : View.GONE);
        refresh();
    }

    static List<LinuxLaunchRecipe.Kind> methods(DesktopExecBackend backend, boolean graphical) {
        if (backend != DesktopExecBackend.TERMUX)
            return List.of(LinuxLaunchRecipe.Kind.MANAGED_GUEST, LinuxLaunchRecipe.Kind.SCRIPT, LinuxLaunchRecipe.Kind.GUEST);
        return graphical ? List.of(LinuxLaunchRecipe.Kind.PROOT, LinuxLaunchRecipe.Kind.SCRIPT)
                : List.of(LinuxLaunchRecipe.Kind.PROOT, LinuxLaunchRecipe.Kind.MANAGED_GUEST, LinuxLaunchRecipe.Kind.SCRIPT);
    }

    private void refreshMethods() {
        var available = methods(backend, graphical);
        if (!kinds.equals(available)) {
            var previous = kinds.get(Math.max(0, method.getSelectedItemPosition()));
            kinds = available;
            updateMethods();
            method.setSelection(Math.max(0, kinds.indexOf(previous)));
        }
    }

    private void updateMethods() {
        String[] labels = getResources().getStringArray(R.array.command_app_linux_methods);
        UiChoiceAdapter.bind(method,
                kinds.stream().map(kind -> kind == LinuxLaunchRecipe.Kind.MANAGED_GUEST
                        ? getContext().getString(R.string.guest_environments) : labels[kind.ordinal()]).toList());
    }

    private LinuxLaunchRecipe.Kind selectedKind() {
        return kinds.get(Math.max(0, method.getSelectedItemPosition()));
    }

    private void refresh() {
        if (!active || !isAttachedToWindow()) {
            if (loadedKind != null) cancel();
            return;
        }
        var kind = selectedKind();
        graphicalAvailable.accept(backend != DesktopExecBackend.TERMUX || kind != LinuxLaunchRecipe.Kind.MANAGED_GUEST);
        keyboardFields.setVisibility(graphical && backend != DesktopExecBackend.TERMUX
                && kind != LinuxLaunchRecipe.Kind.MANAGED_GUEST ? View.VISIBLE : View.GONE);
        if (loadedBackend == backend && loadedKind == kind) return;
        cancel();
        loadedBackend = backend;
        loadedKind = kind;
        load(kind);
    }

    private void load(LinuxLaunchRecipe.Kind kind) {
        boolean proot = kind == LinuxLaunchRecipe.Kind.PROOT;
        boolean managed = kind == LinuxLaunchRecipe.Kind.MANAGED_GUEST;
        magicDesk.setVisibility(kind != LinuxLaunchRecipe.Kind.SCRIPT && !(managed && backend == DesktopExecBackend.TERMUX)
                ? View.VISIBLE : View.GONE);
        prootFields.setVisibility(proot || managed ? View.VISIBLE : View.GONE);
        scriptFields.setVisibility(proot || managed ? View.GONE : View.VISIBLE);
        title.setText(managed ? R.string.guest_environments : R.string.command_app_proot_environment);
        choices.setContentDescription(title.getText());
        scriptTitle.setText(kind == LinuxLaunchRecipe.Kind.GUEST ? R.string.command_app_guest_store : R.string.command_app_linux_script);
        final int expected = generation;
        choices.setAdapter(null);
        if (!proot && !managed) return;
        status.setVisibility(View.VISIBLE);
        status.setText(managed ? R.string.guest_loading : R.string.command_app_proot_loading);
        try {
            if (managed) {
                guestRequest = GuestEnvironmentCatalog.load(getContext(), backend,
                        backend == DesktopExecBackend.TERMUX ? endpoint() : null, (entries, error) -> post(() -> {
                    if (expected != generation) return;
                    var desired=preferred!=null && preferred.backend()==backend ? preferred : null;
                    if (desired!=null && entries.stream().noneMatch(item -> item.id().equals(desired.id()) && item.store().equals(desired.store()))) {
                        status.setText(error!=null ? ShellAccess.usefulMessage(error) : getContext().getString(R.string.guest_select));
                        return; // Never substitute the first installed distribution for a removed environment.
                    }
                    UiChoiceAdapter.bindAdapter(choices,new GuestEnvironmentLabel.Adapter(getContext(),entries,false));
                    if (desired!=null) for (int i=0;i<entries.size();i++) {
                        if (entries.get(i).id().equals(desired.id()) && entries.get(i).store().equals(desired.store())) {
                            choices.setSelection(i); break;
                        }
                    }
                    status.setText(error == null ? getContext().getString(R.string.guest_empty) : ShellAccess.usefulMessage(error));
                    status.setVisibility(error != null || entries.isEmpty() ? View.VISIBLE : View.GONE);
                }));
                return;
            }
            var endpoint = endpoint();
            request = TermuxIntegration.runBackgroundShellCommandForResult(getContext(), endpoint,
                    "proot-distro list --quiet", "MagicDesk PRoot environments", endpoint.homeDirectory,
                    15_000, (result, failure) -> {
                        if (expected != generation) return;
                        request = null;
                        try {
                            if (failure != null) throw new IllegalStateException(ShellAccess.usefulMessage(failure));
                            if (result == null || !result.success()) throw new IllegalStateException(
                                    result == null ? "No proot-distro result" : result.usefulMessage());
                            List<String> names = LinuxLaunchRecipe.parseInstalledProot(result.stdout);
                            UiChoiceAdapter.bind(choices, names);
                            status.setText(R.string.command_app_proot_empty);
                            status.setVisibility(names.isEmpty() ? View.VISIBLE : View.GONE);
                        } catch (RuntimeException error) { status.setText(ShellAccess.usefulMessage(error)); }
                    });
        } catch (RuntimeException error) { status.setText(ShellAccess.usefulMessage(error)); }
    }

    LinuxLaunchRecipe.Environment selected() {
        refresh();
        var kind = selectedKind();
        if (loadedKind != kind || loadedBackend != backend) throw new IllegalArgumentException(getContext().getString(R.string.guest_select));
        if (kind == LinuxLaunchRecipe.Kind.MANAGED_GUEST) {
            Object selection = choices.getSelectedItem();
            if (!(selection instanceof GuestEnvironmentCatalog.Entry item)) throw new IllegalArgumentException(getContext().getString(R.string.guest_select));
            return new LinuxLaunchRecipe.Environment(kind, item.store(), backend, "",
                    backend != DesktopExecBackend.TERMUX && magicDesk.isChecked());
        }
        if (kind != LinuxLaunchRecipe.Kind.PROOT)
            return new LinuxLaunchRecipe.Environment(kind, script.getText().toString(),
                    backend, keyboardFields.getVisibility() == View.VISIBLE ? keyboard.getText().toString() : "",
                    kind == LinuxLaunchRecipe.Kind.GUEST && magicDesk.isChecked());
        Object selected = choices.getSelectedItem();
        if (selected == null) throw new IllegalArgumentException(
                getContext().getString(R.string.command_app_proot_select));
        return new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.PROOT, selected.toString(), backend, "", magicDesk.isChecked());
    }

    TermuxIntegration.Endpoint endpoint() {
        if (backend != DesktopExecBackend.TERMUX) throw new IllegalStateException("Not a Termux environment");
        if (endpoint == null) endpoint = TermuxIntegration.inspect(getContext());
        return endpoint;
    }

    private void cancel() {
        generation++;
        TermuxCommandResultReceiver.cancel(request);
        request = null;
        if (guestRequest != null) {
            try { guestRequest.close(); } catch (java.io.IOException ignored) { }
            guestRequest = null;
        }
        endpoint = null;
        loadedBackend = null;
        loadedKind = null;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refresh();
    }

    @Override protected void onDetachedFromWindow() {
        cancel();
        super.onDetachedFromWindow();
    }
}
