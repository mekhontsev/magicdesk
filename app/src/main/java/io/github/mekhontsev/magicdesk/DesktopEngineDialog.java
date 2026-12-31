package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

/** The choice applies to new workspaces. Setup and access always require a separate action. */
final class DesktopEngineDialog {
    private DesktopEngineDialog() { }

    static void show(Activity activity, boolean canConfigure, Runnable access, Runnable setup, Runnable changed) {
        final boolean selectable = DesktopEngine.systemAvailable();
        final int gap = UiToolLayout.dp(activity, 8);
        var content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(3 * gap, gap, 3 * gap, gap);
        var choices = new RadioGroup(activity);
        if (selectable) {
            var preferred = DesktopEngine.preferred(activity);
            for (var engine : DesktopEngine.values()) {
                var choice = new RadioButton(activity);
                choice.setId(View.generateViewId());
                choice.setTag(engine);
                choice.setMinHeight(UiToolLayout.dp(activity, 48));
                UiAppearance.button(choice, UiColor.ACCENT);
                UiAppearance.text(choice, UiColor.TEXT);
                choices.addView(choice, new RadioGroup.LayoutParams(-1, -2));
                if (engine == preferred) choices.check(choice.getId());
            }
            content.addView(choices);
        }
        var details = new TextView(activity);
        details.setPadding(0, gap, 0, gap);
        details.setTextSize(15);
        UiAppearance.text(details, UiColor.TEXT);
        content.addView(details);
        var scroll = new ScrollView(activity);
        scroll.addView(content);
        var builder = UiDialogs.builder(activity)
                .setTitle(selectable ? R.string.desktop_engine_default : R.string.control_desktop_title)
                .setView(scroll).setNegativeButton(R.string.action_close, null)
                .setPositiveButton(R.string.control_desktop_setup, null);
        if (selectable) builder.setNeutralButton(R.string.action_refresh, null);
        var dialog = builder.create();
        final Runnable render = () -> activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;
            var capabilities = RuntimeCapabilities.current(activity);
            for (int i = 0; i < choices.getChildCount(); ++i) {
                var choice = (RadioButton) choices.getChildAt(i);
                choice.setText(label(activity, (DesktopEngine) choice.getTag(), capabilities));
            }
            var engine = DesktopEngine.preferred(activity);
            details.setText(details(activity, engine, capabilities));
            var action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            boolean needsAccess = !capabilities.missing(RuntimeCapabilities.Service.SHELL).isEmpty();
            action.setVisibility(needsAccess || engine == DesktopEngine.SYSTEM ? View.VISIBLE : View.GONE);
            action.setEnabled(canConfigure);
            action.setText(needsAccess ? R.string.control_access_title : R.string.control_desktop_setup);
            action.setOnClickListener(v -> {
                dialog.dismiss();
                if (needsAccess) access.run();
                else setup.run();
            });
        });
        if (selectable) {
            choices.setOnCheckedChangeListener((group, id) -> {
                var engine = (DesktopEngine) group.findViewById(id).getTag();
                engine.remember(activity);
                changed.run();
                render.run();
            });
            dialog.setOnDismissListener(ignored -> DesktopSetupStatus.removeListener(render));
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> DesktopSetupStatus.refresh(activity));
            DesktopSetupStatus.addListener(render);
            DesktopSetupStatus.refresh(activity);
        } else {
            ShellAccess.StateListener listener = ignored -> render.run();
            dialog.setOnDismissListener(ignored -> ShellAccess.removeStateListener(listener));
            dialog.show();
            ShellAccess.addStateListener(listener);
        }
    }

    private static String label(Activity activity, DesktopEngine engine, RuntimeCapabilities capabilities) {
        return activity.getString(engine.label) + "  \u00b7  "
                + activity.getString(IntegrationStatusDialogs.desktopStatus(engine, capabilities));
    }

    private static String details(Activity activity, DesktopEngine engine, RuntimeCapabilities capabilities) {
        String access = activity.getString(R.string.control_runtime_status, ShellAccess.currentSnapshot().accessLabel());
        if (engine == DesktopEngine.MAGICDESK) {
            int requirement = capabilities.unavailableMessage(engine.service());
            return (DesktopEngine.systemAvailable() ? activity.getString(R.string.composed_desktop)
                    : label(activity, engine, capabilities)) + "\n" + access
                    + (requirement == 0 ? "" : "\n\n" + activity.getString(requirement));
        }
        var snapshot = DesktopSetupStatus.current();
        var message = new StringBuilder(activity.getString(R.string.control_desktop_android,
                android.os.Build.VERSION.RELEASE, android.os.Build.VERSION.SDK_INT));
        message.append('\n').append(access);
        if (snapshot.audit() != null && ShellAccess.isReady()) {
            message.append('\n').append(activity.getString(R.string.control_desktop_freeform,
                    activity.getString(snapshot.audit().freeformEnabled ? R.string.state_on : R.string.state_off)));
            message.append('\n').append(activity.getString(R.string.control_desktop_resizable,
                    activity.getString(snapshot.audit().resizableEnabled ? R.string.state_on : R.string.state_off)));
            message.append('\n').append(activity.getString(snapshot.audit().rebootRequired
                    ? R.string.setup_status_reboot_required : R.string.control_desktop_no_restart));
        }
        final int requirement = capabilities.unavailableMessage(RuntimeCapabilities.Service.DESKTOP);
        if (requirement != 0) message.append("\n\n").append(activity.getString(requirement));
        else message.append("\n\n").append(activity.getString(switch (capabilities.desktopShellMode()) {
            case NATIVE -> R.string.control_desktop_ready_details;
            case BASIC -> R.string.control_desktop_limited_details;
            case UNKNOWN -> R.string.control_desktop_unverified_details;
        }));
        if (ShellAccess.isReady() && !snapshot.error().isEmpty()) message.append("\n\n").append(snapshot.error());
        return message.toString();
    }
}
