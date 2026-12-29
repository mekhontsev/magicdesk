package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Platform projection UI, captions, and optional external output controls. */
public interface PlatformProjectionDriver {
    /** Optional firmware-owned setting, displayed with next-session compatibility options. */
    interface DesktopOption {
        int titleResource();
        int summaryResource();
        boolean isEnabled();
        boolean setEnabled(boolean enabled);
        boolean reset();
    }

    default DesktopOption desktopOption() { return null; }

    /** Recovery only; must not acquire a Desktop or new projection ownership. */
    default void recoverInterruptedDesktopState() { }

    /** Full process exit: release overrides and reject late acquisitions from Desktop. */
    default boolean releaseDesktopStateForExit() { return true; }

    enum Transport {
        NONE,
        WIRED,
        WIRELESS
    }

    /** In-process caller bound to the privileged service's client profile. */
    interface Provider {
        Bundle call(String authority, String method, String argument, Bundle request)
                throws ReflectiveOperationException;
    }

    /** Service side: read the saved preference. Unknown is never equivalent to off. */
    default boolean readProjectionPrivacy(Transport transport, Provider provider)
            throws ReflectiveOperationException, IOException {
        throw new UnsupportedOperationException("No projection privacy setting");
    }

    /** Service side: change only the live compositor filter, not the saved preference. */
    default void setProjectionFilter(Transport transport, boolean enabled)
            throws ReflectiveOperationException, IOException {
        throw new UnsupportedOperationException("No projection privacy filter");
    }

    final class Mode {
        public final String timingKey;
        public final String displayLabel;

        public Mode(final String timingKey, final String displayLabel) {
            this.timingKey = timingKey == null ? "" : timingKey;
            this.displayLabel = displayLabel == null ? "" : displayLabel;
        }
    }

    final class ModeSelection {
        public final Mode current;
        public final Mode target;
        public final Mode defaultTarget;
        public final List<Mode> availableModes;
        public final boolean configurable;
        public final boolean systemDefaultAvailable;
        public final boolean systemDefaultSelected;

        public ModeSelection(
                final Mode current,
                final Mode target,
                final Mode defaultTarget,
                final List<Mode> availableModes,
                final boolean configurable) {
            this(
                    current,
                    target,
                    defaultTarget,
                    availableModes,
                    configurable,
                    false,
                    false);
        }

        public ModeSelection(
                final Mode current,
                final Mode target,
                final Mode defaultTarget,
                final List<Mode> availableModes,
                final boolean configurable,
                final boolean systemDefaultAvailable,
                final boolean systemDefaultSelected) {
            this.current = current;
            this.target = target;
            this.defaultTarget = defaultTarget;
            this.availableModes = availableModes == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(
                            new ArrayList<>(availableModes));
            this.configurable = configurable;
            this.systemDefaultAvailable = systemDefaultAvailable;
            this.systemDefaultSelected = systemDefaultAvailable
                    && systemDefaultSelected;
        }

        public ModeSelection withPreferredTiming(final String timingKey) {
            if (!configurable) {
                return this;
            }
            Mode preferred = defaultTarget;
            final boolean selectSystemDefault = systemDefaultAvailable
                    && (timingKey == null || timingKey.isEmpty());
            if (!selectSystemDefault && timingKey != null) {
                for (final Mode mode : availableModes) {
                    if (timingKey.equals(mode.timingKey)) {
                        preferred = mode;
                        break;
                    }
                }
            }
            return new ModeSelection(
                    current,
                    preferred,
                    defaultTarget,
                    availableModes,
                    true,
                    systemDefaultAvailable,
                    selectSystemDefault);
        }
    }

    /** Whether MagicDesk can configure this platform's external output. */
    boolean supportsOutputConfiguration();

    /** Whether this platform exposes a verified wireless-display connection UI. */
    boolean hasWirelessConnectionUi(Context context);

    boolean openWirelessConnectionUi(Activity activity);

    ModeSelection readExternalDisplayModes(
            Context context,
            int displayId,
            String preferredTiming);

    /** Relinquish a previously selected output mode to the system. */
    void releaseExternalDisplayMode(int displayId) throws IOException;

    /** Apply the physical output mode before desktop tasks are launched. */
    void prepareExternalDisplay(
            Context context,
            int physicalDisplayId, String uniqueId,
            DisplayProfileStore.Profile profile) throws IOException;

    boolean setDesktopTransports(java.util.Set<Transport> transports);
}
