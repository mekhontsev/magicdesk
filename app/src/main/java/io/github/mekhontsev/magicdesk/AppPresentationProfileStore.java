package io.github.mekhontsev.magicdesk;

import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Persists explicit per-application presentation profiles. */
final class AppPresentationProfileStore {
    private static final CopyOnWriteArrayList<Watch> watches = new CopyOnWriteArrayList<>();

    static final class Watch implements AutoCloseable {
        private final AppIdentity application;
        private final Runnable changed;

        private Watch(AppIdentity application, Runnable changed) {
            this.application = application;
            this.changed = changed;
        }

        @Override public void close() { watches.remove(this); }
    }

    static Watch watch(AppIdentity application, Runnable changed) {
        var watch = new Watch(application, changed);
        watches.add(watch);
        return watch;
    }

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
        return save(application, new AppPresentationProfile(scalePercent));
    }

    static boolean reset(final AppIdentity application) {
        requireApplication(application);
        return save(application, null);
    }

    private static boolean save(AppIdentity application, AppPresentationProfile profile) {
        if (!DesktopStateStore.update(state -> {
            if (profile == null) state.appPresentations.remove(application);
            else state.appPresentations.put(application, profile);
        })) return false;
        // Invalidate after commit. Each owner reads the latest value on its own thread.
        for (var watch : watches) if (watch.application.equals(application)) watch.changed.run();
        return true;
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
