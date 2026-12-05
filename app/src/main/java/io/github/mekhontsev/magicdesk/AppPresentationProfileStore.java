package io.github.mekhontsev.magicdesk;

import java.util.Map;

/** Persists explicit per-application presentation profiles. */
final class AppPresentationProfileStore {
    private AppPresentationProfileStore() {
    }

    static AppPresentationProfile load(final AppIdentity application) {
        if (!isUserApplication(application)) {
            return null;
        }
        return DesktopStateStore.presentation(application);
    }

    static Map<AppIdentity, AppPresentationProfile> loadAll() {
        return DesktopStateStore.presentations();
    }

    static boolean setScale(
            final AppIdentity application,
            final int scalePercent) {
        requireApplication(application);
        if (!AppPresentationProfile.isValidScale(scalePercent)) {
            throw new IllegalArgumentException(
                    "application scale must be between "
                            + AppPresentationProfile.MIN_SCALE_PERCENT
                            + " and "
                            + AppPresentationProfile.MAX_SCALE_PERCENT);
        }
        final AppPresentationProfile profile =
                new AppPresentationProfile(scalePercent);
        return DesktopStateStore.update(state ->
                state.appPresentations.put(application, profile));
    }

    static boolean reset(final AppIdentity application) {
        requireApplication(application);
        return DesktopStateStore.update(state ->
                state.appPresentations.remove(application));
    }

    private static void requireApplication(final AppIdentity application) {
        if (!isUserApplication(application)) {
            throw new IllegalArgumentException("invalid application identity");
        }
    }

    private static boolean isUserApplication(final AppIdentity application) {
        return application != null && AppPresentationProfile.supportsPackage(application.packageName);
    }
}
