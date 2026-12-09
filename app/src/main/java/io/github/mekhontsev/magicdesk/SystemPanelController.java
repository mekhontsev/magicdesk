package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;

import static io.github.mekhontsev.magicdesk.UiColor.TEXT;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class SystemPanelController {
    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final DesktopNetworkStatus mNetwork;
    private final UiSubscriptions mStatus = new UiSubscriptions();

    private LinearLayout mPanel;
    private Button mNetworkButton;

    SystemPanelController(
            final DesktopShellActivity activity,
            final DesktopUiFactory ui, final DesktopNetworkStatus network) {
        mActivity = activity;
        mUi = ui;
        mNetwork = network;
    }

    LinearLayout createPanel() {
        final LinearLayout panel = new LinearLayout(mActivity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(4), dp(12), dp(12));
        panel.setBackground(mUi.menuSurface());
        panel.setVisibility(View.GONE);
        panel.setClickable(true);
        panel.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(final View view) {
                        mActivity.setQuickControlsVisible(true);
                        mStatus.start(scope -> mNetwork.observe(scope, link -> {
                            mNetworkButton.setText(link.label);
                            mUi.setControlIcon(mNetworkButton, link.icon);
                        }));
                    }

                    @Override
                    public void onViewDetachedFromWindow(final View view) {
                        mActivity.setQuickControlsVisible(false);
                        mStatus.stop();
                    }
                });
        mPanel = panel;
        return panel;
    }

    void toggle(ShellComposition.Kind anchor) {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (panels == null || mPanel == null) {
            return;
        }
        if (panels.isRequested(mPanel)) {
            mActivity.hideAllPanels();
            return;
        }
        mActivity.captureInteractionStackForPanel();
        render();

        final Rect area = mActivity.getDesktopPanelAreaBounds();
        final int areaWidth = area.width();
        final int areaHeight = area.height();
        final int width = mUi.menuWidth(areaWidth, dp(8));
        final int maxHeight = Math.max(1,
                areaHeight - dp(16));
        mPanel.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        final int height = Math.min(maxHeight, mPanel.getMeasuredHeight());
        if (!panels.show(
                mPanel,
                panels.besideComponent(anchor, width, height, true, dp(8), dp(8)),
                false,
                mActivity.getString(R.string.section_quick_controls))) {
            mActivity.setErrorStatus(
                    "PANEL-001",
                    mActivity.getString(
                            R.string.status_desktop_panel_unavailable));
        }
    }

    private void render() {
        mPanel.removeAllViews();

        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        final TextView title = new TextView(mActivity);
        title.setText(R.string.section_quick_controls);
        UiAppearance.text(title, TEXT);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        final ImageButton settings = mUi.menuIconButton(
                R.drawable.ic_settings, R.string.action_settings);
        settings.setOnClickListener(view -> mActivity.openSettings());
        final LinearLayout.LayoutParams settingsParams =
                new LinearLayout.LayoutParams(
                        dp(48), dp(48));
        header.addView(settings, settingsParams);

        final ImageButton close = mUi.menuIconButton(
                R.drawable.ic_close, R.string.action_close);
        close.setOnClickListener(view -> mActivity.hideAllPanels());
        header.addView(close, new LinearLayout.LayoutParams(
                dp(48), dp(48)));
        mActivity.registerAutomationUiElement(settings,
                "quick_controls.settings", "button", mActivity.getString(R.string.action_settings));
        mActivity.registerAutomationUiElement(close,
                "quick_controls.close", "button", mActivity.getString(R.string.action_close));
        mPanel.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        final LinearLayout content = new LinearLayout(mActivity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(4), 0, 0);
        mUi.addControlSection(content, R.string.appearance_network, dp(10));
        mNetworkButton = mUi.controlAction(R.string.state_unavailable,
                R.drawable.ic_network_off, UiColor.SURFACE);
        mNetworkButton.setTooltipText(mActivity.getString(R.string.action_wireless_settings));
        mNetworkButton.setOnClickListener(view -> {
            mActivity.hideAllPanels();
            mActivity.invokeDesktopAction("wireless-settings");
        });
        content.addView(mNetworkButton, new LinearLayout.LayoutParams(-1, mUi.menuItemHeight()));
        mActivity.registerAutomationUiElement(mNetworkButton, "quick_controls.network", "button",
                mActivity.getString(R.string.action_wireless_settings));
        mActivity.populateSystemControls(content, dp(10));

        final ScrollView scroll = new ScrollView(mActivity);
        scroll.setFillViewport(false);
        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        mPanel.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
