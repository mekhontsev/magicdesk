package io.github.mekhontsev.magicdesk;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings switch between Android and the phone Desktop. It is an active tile:
 * SystemUI binds it for a click or after {@link PhoneDesktopMode#refreshTile}, so opening
 * the shade does not start MagicDesk's process.
 */
public final class PhoneDesktopTileService extends TileService {
    @Override
    public void onTileAdded() {
        update();
    }

    @Override
    public void onStartListening() {
        update();
    }

    @Override
    public void onClick() {
        // A start or close is already changing the phone; another request would be refused.
        if (!PhoneDesktopMode.available() || DesktopOperations.isSessionTransitionInProgress()) {
            update();
            return;
        }
        startActivityAndCollapse(PhoneDesktopMode.tileClick(this));
    }

    private void update() {
        final Tile tile = getQsTile();
        if (tile == null) return;
        final boolean available = PhoneDesktopMode.available();
        tile.setState(!available ? Tile.STATE_UNAVAILABLE
                : PhoneDesktopMode.active() ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle(available ? null : getString(R.string.capability_android_15_required));
        tile.updateTile();
    }
}
