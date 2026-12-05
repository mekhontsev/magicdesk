package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;

/** Matches an Android launch entry point and its activity-alias target. */
final class LaunchActivityIdentity {
    private final String mPackageName;
    private final int mUserId;
    private final ComponentName mRequestedComponent;
    private final ComponentName mResolvedComponent;
    private final boolean mPackageScoped;

    private LaunchActivityIdentity(
            final int userId,
            final String packageName,
            final ComponentName requestedComponent,
            final ComponentName resolvedComponent,
            final boolean packageScoped) {
        if (userId < 0 || packageName == null || packageName.isEmpty()
                || (!packageScoped
                        && (requestedComponent == null
                                || resolvedComponent == null))
                || (requestedComponent != null
                        && !packageName.equals(
                                requestedComponent.getPackageName()))
                || (resolvedComponent != null
                        && !packageName.equals(
                                resolvedComponent.getPackageName()))) {
            throw new IllegalArgumentException("invalid launch identity");
        }
        mPackageName = packageName;
        mUserId = userId;
        mRequestedComponent = requestedComponent;
        mResolvedComponent = resolvedComponent;
        mPackageScoped = packageScoped;
    }

    static LaunchActivityIdentity resolve(
            final int userId,
            final PackageManager packageManager,
            final ComponentName requestedComponent) {
        ComponentName resolvedComponent = requestedComponent;
        try {
            final ActivityInfo info = packageManager.getActivityInfo(
                    requestedComponent,
                    PackageManager.ComponentInfoFlags.of(0));
            if (info.targetActivity != null
                    && !info.targetActivity.isEmpty()) {
                resolvedComponent = ComponentName.createRelative(
                        info.packageName, info.targetActivity);
            }
        } catch (PackageManager.NameNotFoundException
                | IllegalArgumentException ignored) {
            // Exact component matching remains valid for unresolved entries.
        }
        return new LaunchActivityIdentity(
                userId,
                requestedComponent.getPackageName(),
                requestedComponent,
                resolvedComponent,
                false);
    }

    static LaunchActivityIdentity resolve(
            final int userId,
            final PackageManager packageManager,
            final AppLaunchTarget target) {
        if (packageManager == null || target == null) {
            throw new IllegalArgumentException(
                    "package manager and launch target are required");
        }
        if (target.activityClassName.isEmpty()) {
            return packageScoped(userId, target.packageName, null);
        }
        return resolve(userId, packageManager, new ComponentName(
                target.packageName, target.activityClassName));
    }

    static LaunchActivityIdentity packageScoped(
            final int userId,
            final String packageName,
            final ComponentName publishedComponent) {
        return new LaunchActivityIdentity(
                userId,
                packageName,
                publishedComponent,
                publishedComponent,
                true);
    }

    ComponentName requestedComponent() {
        return mRequestedComponent;
    }

    boolean matchesStart(final Intent intent, final String packageName) {
        if (intent == null) {
            return false;
        }
        final ComponentName component = intent.getComponent();
        return component != null ? matches(component)
                : matchesPackage(PackageNameValidator.isSafe(intent.getPackage())
                        ? intent.getPackage() : packageName);
    }

    boolean matches(final ComponentName observedComponent) {
        return observedComponent != null && (mPackageScoped
                ? mPackageName.equals(observedComponent.getPackageName())
                : matches(
                mPackageName,
                mRequestedComponent.getClassName(),
                mResolvedComponent.getClassName(),
                observedComponent.getPackageName(),
                observedComponent.getClassName()));
    }

    boolean matchesPackage(final ComponentName observedComponent) {
        return observedComponent != null
                && matchesPackage(observedComponent.getPackageName());
    }

    boolean matchesPackage(final String observedPackageName) {
        return matchesPackage(mPackageName, observedPackageName);
    }

    boolean ownsTask(final int userId, final String packageName) {
        return userId == mUserId && matchesPackage(packageName);
    }

    boolean matchesTask(final TaskRepository.TaskEntry task) {
        if (task == null || !ownsTask(task.userId, task.packageName)) {
            return false;
        }
        return mPackageScoped
                || matchesFlattened(task.componentName)
                || matchesFlattened(task.topActivityName);
    }

    boolean matchesTask(final FrameworkTaskSnapshot task) {
        if (task == null || task.userId != mUserId) {
            return false;
        }
        if (mPackageScoped) {
            return matchesPackage(task.rootComponent)
                    || matchesPackage(task.topComponent)
                    || matchesPackage(task.packageName)
                    || matchesPackage(task.topPackage);
        }
        return matches(task.rootComponent)
                || matches(task.topComponent)
                || matchesFlattened(task.componentName)
                || matchesFlattened(task.topActivityName);
    }

    private boolean matchesFlattened(final String flattened) {
        if (flattened == null) {
            return false;
        }
        final int separator = flattened.indexOf('/');
        if (separator <= 0 || separator == flattened.length() - 1) {
            return false;
        }
        final String packageName = flattened.substring(0, separator);
        final String rawClassName = flattened.substring(separator + 1);
        final String className = rawClassName.startsWith(".")
                ? packageName + rawClassName : rawClassName;
        return matches(
                mPackageName,
                mRequestedComponent.getClassName(),
                mResolvedComponent.getClassName(),
                packageName,
                className);
    }

    static boolean matchesPackage(
            final String packageName,
            final String observedPackageName) {
        return packageName != null && packageName.equals(observedPackageName);
    }

    static boolean matches(
            final String packageName,
            final String requestedClassName,
            final String resolvedClassName,
            final String observedPackageName,
            final String observedClassName) {
        return packageName.equals(observedPackageName)
                && (requestedClassName.equals(observedClassName)
                || resolvedClassName.equals(observedClassName));
    }
}
