package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;

import java.io.IOException;

public final class DisplayProfileController {
    private static final String TAG = "MagicDeskDisplayProfile";

    private final Context mContext;
    private final Host mHost;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mRefresh = this::refreshAfterDisplayChange;

    private DisplayManager.DisplayListener mDisplayListener;
    private DisplayProfileStore.Profile mProfile;
    private String mProfileDisplayKey;

    DisplayProfileController(final Context context, final Host host) {
        mContext = context;
        mHost = host;
    }

    void start() {
        final DisplayManager displayManager =
                mContext.getSystemService(DisplayManager.class);
        if (displayManager == null || mDisplayListener != null) {
            return;
        }
        mDisplayListener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(final int displayId) {
                scheduleRefresh(this);
            }

            @Override
            public void onDisplayRemoved(final int displayId) {
                scheduleRefresh(this);
            }

            @Override
            public void onDisplayChanged(final int displayId) {
                scheduleRefresh(this);
            }
        };
        displayManager.registerDisplayListener(mDisplayListener, mHandler);
    }

    void stop() {
        mHandler.removeCallbacks(mRefresh);
        final DisplayManager displayManager =
                mContext.getSystemService(DisplayManager.class);
        if (displayManager != null && mDisplayListener != null) {
            displayManager.unregisterDisplayListener(mDisplayListener);
        }
        mDisplayListener = null;
    }

    DisplayProfileStore.Profile getProfile() {
        if (mProfile != null) {
            return mProfile;
        }
        return loadCurrentProfile(resolveProfileKey());
    }

    private DisplayProfileStore.Profile loadCurrentProfile(final String displayKey) {
        final Display profileDisplay = getProfileDisplay();
        mProfile = loadProfile(
                displayKey,
                initialDpi(profileDisplay),
                mHost.getDesktopOutput(), mHost.getSessionPolicy());
        mProfileDisplayKey = displayKey;
        mHost.onDisplayProfileReset();
        return mProfile;
    }

    void save() {
        if (mHost.getSessionPolicy().usesSavedDisplayProfile(
                mHost.getDesktopOutput())) {
            DisplayProfileStore.save(getProfile());
        }
    }

    void refreshForDisplay() {
        final String displayKey = resolveProfileKey();
        if (mProfile != null && displayKey.equals(mProfileDisplayKey)) {
            return;
        }
        loadCurrentProfile(displayKey);
    }

    void reloadStoredProfile() {
        mProfile = null;
        getProfile();
    }

    String getDisplayLabel() {
        final Display display = getProfileDisplay();
        return display == null
                ? mContext.getString(R.string.profile_default)
                : DisplayNames.name(display);
    }

    /** The suggested density; on the built-in screen it is offered, never applied by default. */
    int getRecommendedDpi() {
        final Display display = getProfileDisplay();
        if (display != null && display.getDisplayId() == Display.DEFAULT_DISPLAY) {
            final Display.Mode mode = display.getMode();
            return mode == null ? DesktopPreferences.SYSTEM_DESKTOP_DPI
                    : DisplayDensityPolicy.recommendedBuiltInDpi(mode.getPhysicalWidth(),
                            mode.getPhysicalHeight(), DisplayMetrics.DENSITY_DEVICE_STABLE);
        }
        return initialDpi(display);
    }

    public static DisplayProfileStore.Profile prepareExternalProfile(
            final Context context, final int physicalDisplayId) {
        if (context == null || physicalDisplayId <= 0) {
            return null;
        }
        return loadPreparedProfile(
                context,
                prepareTarget(
                        context,
                        DesktopDisplayTarget.wired(physicalDisplayId)));
    }

    static DesktopDisplayTarget prepareTarget(
            final Context context,
            final DesktopDisplayTarget target) {
        if (target == null
                || target.output.kind == DesktopDisplayOutput.Kind.BUILT_IN
                || target.output.hasProfile()) {
            return target;
        }
        final DisplayManager manager = context == null
                ? null : context.getSystemService(DisplayManager.class);
        final Display display = manager == null
                ? null : manager.getDisplay(target.output.displayId);
        if (display == null) {
            return target;
        }
        return target.withProfile(
                stableProfileKey(
                        target.output.kind,
                        readDisplayUniqueId(target.output.displayId),
                        display.getName(),
                        display.getMode()));
    }

    static DisplayProfileStore.Profile loadPreparedProfile(
            final Context context,
            final DesktopDisplayTarget target) {
        return loadPreparedProfile(context, target, DesktopSessionPolicy.USER);
    }

    static DisplayProfileStore.Profile loadPreparedProfile(
            final Context context,
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) {
        if (context == null || target == null || !target.output.hasProfile()) {
            return null;
        }
        final DisplayManager manager =
                context.getSystemService(DisplayManager.class);
        final Display display = manager == null
                ? null : manager.getDisplay(target.output.displayId);
        if (display == null) {
            return null;
        }
        return loadProfile(target.output.profileKey, initialDpi(display),
                target.output, policy);
    }

    static DisplayProfileStore.Profile loadProfile(
            final String key, final int defaultDpi,
            final DesktopDisplayOutput output,
            final DesktopSessionPolicy policy) {
        if (policy.usesSavedDisplayProfile(output)) {
            return DisplayProfileStore.load(key, defaultDpi);
        }
        final DisplayProfileStore.Profile profile =
                new DisplayProfileStore.Profile(key);
        profile.dpi = DisplayMetrics.DENSITY_DEFAULT;
        return profile;
    }

    private void refreshAfterDisplayChange() {
        if (mHost.isActivityUnavailable()) {
            return;
        }
        refreshForDisplay();
    }

    private void scheduleRefresh(final DisplayManager.DisplayListener source) {
        if (source == mDisplayListener && !mHandler.hasCallbacks(mRefresh)) {
            mHandler.post(mRefresh);
        }
    }

    private String resolveProfileKey() {
        final DesktopDisplayOutput output = mHost.getDesktopOutput();
        final String explicitProfileKey = output == null ? "" : output.profileKey;
        if (!explicitProfileKey.isEmpty()) {
            return explicitProfileKey;
        }
        final Display profileDisplay = getProfileDisplay();
        if (profileDisplay == null) {
            return "display:default";
        }
        return profileKey(profileDisplay);
    }

    private static String profileKey(final Display profileDisplay) {
        return stableProfileKey(
                null,
                readDisplayUniqueId(profileDisplay.getDisplayId()),
                profileDisplay.getName(),
                profileDisplay.getMode());
    }

    static String stableProfileKey(
            final DesktopDisplayOutput.Kind kind,
            final String uniqueId,
            final String name,
            final Display.Mode mode) {
        return DisplayProfiles.key(kind, uniqueId, name,
                mode == null ? 0 : mode.getPhysicalWidth(), mode == null ? 0 : mode.getPhysicalHeight());
    }

    private static String readDisplayUniqueId(final int displayId) {
        try {
            return DesktopDisplayCatalog.systemUniqueId(displayId);
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "Cannot read stable display id=" + displayId, error);
            return "";
        }
    }

    private Display getProfileDisplay() {
        final DisplayManager manager =
                mContext.getSystemService(DisplayManager.class);
        final Display current = mHost.getDisplay();
        if (manager == null) {
            return current;
        }
        final DesktopDisplayOutput output = mHost.getDesktopOutput();
        final int profileDisplayId = output == null ? Display.INVALID_DISPLAY : output.displayId;
        if (profileDisplayId > Display.DEFAULT_DISPLAY) {
            final Display profileDisplay = manager.getDisplay(profileDisplayId);
            if (profileDisplay != null) {
                return profileDisplay;
            }
        }
        return current;
    }

    private static int initialDpi(final Display display) {
        // The built-in screen keeps the phone's own density unless the user chooses another.
        if (display == null
                || display.getDisplayId() == Display.DEFAULT_DISPLAY) {
            return DesktopPreferences.SYSTEM_DESKTOP_DPI;
        }
        final Display.Mode mode = display.getMode();
        if (mode == null) {
            return DisplayDensityPolicy.recommendedExternalDpi(
                    0, 0, DisplayMetrics.DENSITY_DEVICE_STABLE);
        }
        return DisplayDensityPolicy.recommendedExternalDpi(
                mode.getPhysicalWidth(),
                mode.getPhysicalHeight(),
                DisplayMetrics.DENSITY_DEVICE_STABLE);
    }

    /**
     * The density of Desktop on the built-in screen: the choice saved for that screen, which
     * also seeds displays created from it, or else the phone's own density. Android persists
     * this override globally, so Desktop changes it only after an explicit choice.
     */
    static int builtInDesktopDpi(final Context context) {
        final DisplayManager manager = context.getSystemService(DisplayManager.class);
        final Display display = manager == null ? null : manager.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            return DesktopPreferences.SYSTEM_DESKTOP_DPI;
        }
        final DisplayProfileStore.Profile profile = DisplayProfileStore.load(profileKey(display),
                DesktopPreferences.SYSTEM_DESKTOP_DPI);
        return profile.dpiExplicit ? profile.dpi : DesktopPreferences.SYSTEM_DESKTOP_DPI;
    }

    interface Host {
        boolean isActivityUnavailable();

        Display getDisplay();

        DesktopDisplayOutput getDesktopOutput();

        DesktopSessionPolicy getSessionPolicy();

        void onDisplayProfileReset();

    }

}
