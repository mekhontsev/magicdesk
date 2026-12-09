package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.media.AudioManager;
import android.view.MotionEvent;
import android.widget.ImageButton;

/** Only components used by the current layout subscribe to Android state. */
final class TaskbarStatusIndicators {
    private final ImageButton network, volume;
    private final DesktopMediaVolume media;
    private final UiSubscriptions connectivity = new UiSubscriptions(), audio = new UiSubscriptions();
    private final DesktopNetworkStatus routes;

    TaskbarStatusIndicators(ImageButton network, ImageButton volume, DesktopMediaVolume media,
            DesktopNetworkStatus routes) {
        this.routes = routes;
        this.network = network;
        this.volume = volume;
        this.media = media;
        volume.setOnGenericMotionListener((view, event) -> {
            if (event.getActionMasked() != MotionEvent.ACTION_SCROLL) return false;
            float delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (delta == 0) return false;
            media.adjust(delta > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER);
            return true;
        });
    }

    void show(boolean showNetwork, boolean showVolume) {
        if (showNetwork) connectivity.start(scope -> routes.observe(scope, this::render));
        else connectivity.stop();
        if (showVolume) audio.start(scope -> media.observe(scope, this::renderVolume));
        else audio.stop();
    }

    void close() {
        ResourceCleanup.run(connectivity::stop, audio::stop);
    }

    private void render(DesktopNetworkStatus.Link state) {
        UiAppearance.icon(network, state.icon, state == DesktopNetworkStatus.Link.OFFLINE || state == DesktopNetworkStatus.Link.UNKNOWN ? UiColor.MUTED : UiColor.TEXT);
        describe(network, network.getContext().getString(state.label));
    }

    private void renderVolume(DesktopMediaVolume.Level level) {
        Context context = volume.getContext();
        boolean muted = level != null && (level.muted() || level.value() == 0);
        UiAppearance.icon(volume, muted ? R.drawable.ic_volume_off : R.drawable.ic_volume, UiColor.TEXT);
        describe(volume, level == null ? context.getString(R.string.audio_unavailable)
                : muted ? context.getString(R.string.volume_status_muted)
                : context.getString(R.string.volume_status_level, Math.round(level.value() * 100f / Math.max(1, level.max()))));
    }

    private static void describe(ImageButton button, String text) {
        button.setContentDescription(text);
        button.setTooltipText(text);
    }
}
