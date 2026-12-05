package io.github.mekhontsev.magicdesk;

import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Applies stored presentation profiles to tasks already owned by a desktop. */
final class AppPresentationRuntimeController {
    interface DensityApplier {
        boolean apply(
                int[] taskIds,
                int densityDpi,
                TaskRepository.ActionCallback callback);
    }

    private static final String TAG = "MagicDeskPresentation";

    private final AppProfile mAppProfile;
    private final DensityApplier mDensityApplier;
    private final Runnable mRefresh;
    private final Map<Integer, DensityAttempt> mAttempts = new LinkedHashMap<>();

    // This controller owns one Android profile; project durable identities once at reload.
    private Map<String, AppPresentationProfile> mProfiles =
            Collections.emptyMap();

    AppPresentationRuntimeController(
            final AppProfile profile,
            final DensityApplier densityApplier,
            final Runnable refresh) {
        mAppProfile = profile;
        mDensityApplier = densityApplier;
        mRefresh = refresh;
    }

    void start() {
        mAttempts.clear();
        reloadProfiles();
    }

    void stop() {
        mAttempts.clear();
        mProfiles = Collections.emptyMap();
    }

    void resetAttempts() {
        mAttempts.clear();
    }

    void forgetTask(final int taskId) {
        if (!mAttempts.isEmpty()) mAttempts.remove(taskId);
    }

    void observe(
            final List<TaskRepository.TaskEntry> tasks,
            final int displayDensityDpi) {
        if (tasks == null || tasks.isEmpty() || mProfiles.isEmpty()) {
            mAttempts.clear();
            return;
        }
        final Set<Integer> missing = mAttempts.isEmpty() ? null : new HashSet<>(mAttempts.keySet());
        Map<Integer, List<TaskRepository.TaskEntry>> updates = null;
        for (final TaskRepository.TaskEntry task : tasks) {
            if (!isApplicationTask(task)) {
                continue;
            }
            final AppPresentationProfile profile =
                    mProfiles.get(task.packageName);
            if (profile == null) {
                continue;
            }
            final DensityAttempt attempt = missing == null ? null : mAttempts.get(task.taskId);
            final boolean sameOwner = attempt != null && attempt.packageName.equals(task.packageName);
            if (sameOwner) missing.remove(task.taskId);
            if (displayDensityDpi <= 0) continue;
            final int desiredDensity =
                    DesktopTaskPresentationPolicy.resolveDensityDpi(
                            profile, displayDensityDpi);
            if (task.densityDpi == desiredDensity) {
                forgetTask(task.taskId);
                continue;
            }
            if (sameOwner && attempt.densityDpi == desiredDensity
                    && attempt.observedDensityDpi == task.densityDpi) continue;
            if (updates == null) updates = new LinkedHashMap<>();
            updates.computeIfAbsent(
                    Integer.valueOf(desiredDensity),
                    ignored -> new ArrayList<>()).add(task);
        }
        if (missing != null) mAttempts.keySet().removeAll(missing);
        if (updates == null) return;
        for (final Map.Entry<Integer, List<TaskRepository.TaskEntry>> update
                : updates.entrySet()) {
            submitAutomatic(update.getValue(), update.getKey().intValue());
        }
    }

    boolean applyStoredApplication(
            final AppIdentity application,
            final int densityDpi,
            final List<TaskRepository.TaskEntry> tasks,
            final TaskRepository.ActionCallback callback) {
        reloadProfiles();
        final List<TaskRepository.TaskEntry> matchingTasks = new ArrayList<>();
        if (tasks != null) {
            for (final TaskRepository.TaskEntry task : tasks) {
                if (isApplicationTask(task)
                        && application.profileSerialNumber == mAppProfile.serialNumber
                        && application.packageName.equals(task.packageName)) {
                    matchingTasks.add(task);
                }
            }
        }
        if (matchingTasks.isEmpty()) {
            complete(callback, true, "no live application tasks");
            return true;
        }
        markAttempts(matchingTasks, densityDpi);
        final boolean accepted = mDensityApplier.apply(
                taskIds(matchingTasks),
                densityDpi,
                result -> {
                    if (mRefresh != null) {
                        mRefresh.run();
                    }
                    if (callback != null) {
                        callback.onComplete(result);
                    }
                });
        return accepted;
    }

    private void submitAutomatic(
            final List<TaskRepository.TaskEntry> tasks,
            final int densityDpi) {
        markAttempts(tasks, densityDpi);
        final boolean accepted = mDensityApplier.apply(
                taskIds(tasks),
                densityDpi,
                result -> {
                    if (!result.success) {
                        Log.w(TAG, "automatic task density failed: "
                                + result.message);
                    }
                    if (mRefresh != null) {
                        mRefresh.run();
                    }
                });
        if (!accepted) {
            // The observer lifecycle will clear attempts when it reconnects.
            Log.w(TAG, "automatic task density was not accepted");
        }
    }

    private void reloadProfiles() {
        final Map<String, AppPresentationProfile> profiles = new LinkedHashMap<>();
        AppPresentationProfileStore.loadAll().forEach((application, profile) -> {
            if (application.profileSerialNumber == mAppProfile.serialNumber)
                profiles.put(application.packageName, profile);
        });
        mProfiles = profiles;
    }

    private void markAttempts(
            final List<TaskRepository.TaskEntry> tasks,
            final int densityDpi) {
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task.densityDpi == densityDpi || !mProfiles.containsKey(task.packageName)) {
                forgetTask(task.taskId);
            } else {
                mAttempts.put(task.taskId, new DensityAttempt(task.packageName, densityDpi, task.densityDpi));
            }
        }
    }

    private boolean isApplicationTask(
            final TaskRepository.TaskEntry task) {
        return task != null
                && task.taskId >= 0
                && mAppProfile.owns(task.userId)
                && !BuildConfig.APPLICATION_ID.equals(task.packageName)
                && DesktopManagedTaskPolicy
                        .isControllableApplicationTask(task);
    }

    private static int[] taskIds(
            final List<TaskRepository.TaskEntry> tasks) {
        final int[] taskIds = new int[tasks.size()];
        for (int index = 0; index < tasks.size(); index++) {
            taskIds[index] = tasks.get(index).taskId;
        }
        return taskIds;
    }

    private static void complete(
            final TaskRepository.ActionCallback callback,
            final boolean success,
            final String message) {
        if (callback != null) {
            callback.onComplete(new TaskRepository.ActionResult(
                    success, message));
        }
    }

    private record DensityAttempt(String packageName, int densityDpi, int observedDensityDpi) {}
}
