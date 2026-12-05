package io.github.mekhontsev.magicdesk;

import android.util.Log;
import android.view.SurfaceControl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Executor;

/** Owns an organizer-created task display area and its Binder lifetime. */
final class TaskDisplayAreaHandle {
    private static final String TAG = "MagicDeskDisplayArea";

    enum Parent {
        ROOT(0),
        DEFAULT_TASK_CONTAINER(1);

        private final int mFeatureId;

        Parent(final int featureId) {
            mFeatureId = featureId;
        }

        int featureId() {
            return mFeatureId;
        }
    }

    private final Object mOrganizer;
    private final Object mToken;
    private final SurfaceControl mLeash;
    private final int mFeatureId;
    private boolean mClosed;
    private boolean mLeashReleased;

    private TaskDisplayAreaHandle(
            final Object organizer,
            final Object token,
            final SurfaceControl leash,
            final int featureId) {
        mOrganizer = organizer;
        mToken = token;
        mLeash = leash;
        mFeatureId = featureId;
    }

    static TaskDisplayAreaHandle create(
            final int displayId,
            final Parent parent,
            final String name) throws ReflectiveOperationException {
        return create(displayId, parent, name, false);
    }

    static TaskDisplayAreaHandle createWithSurface(
            final int displayId,
            final Parent parent,
            final String name) throws ReflectiveOperationException {
        return create(displayId, parent, name, true);
    }

    private static TaskDisplayAreaHandle create(
            final int displayId,
            final Parent parent,
            final String name,
            final boolean retainLeash) throws ReflectiveOperationException {
        if (parent == null) {
            throw new IllegalArgumentException(
                    "task display area requires a parent");
        }
        final Class<?> organizerClass = Class.forName(
                "android.window.DisplayAreaOrganizer");
        final Executor directExecutor = Runnable::run;
        final Object organizer = organizerClass.getConstructor(Executor.class)
                .newInstance(directExecutor);
        final Object appeared = organizerClass.getMethod(
                "createTaskDisplayArea",
                Integer.TYPE,
                Integer.TYPE,
                String.class)
                .invoke(
                        organizer,
                        Integer.valueOf(displayId),
                        Integer.valueOf(parent.featureId()),
                        name);
        final Object areaInfo = appeared.getClass()
                .getMethod("getDisplayAreaInfo")
                .invoke(appeared);
        final Object token = HiddenTaskApi.getContainerToken(areaInfo);
        final int featureId = HiddenTaskApi.getContainerFeatureId(areaInfo);
        final SurfaceControl leash = surfaceLeashOf(appeared);
        if (!retainLeash) {
            releaseSurface(leash);
        }
        Log.i(TAG, "created task display area feature=" + featureId
                + " display=" + displayId + " name=" + name);
        return new TaskDisplayAreaHandle(
                organizer, token, retainLeash ? leash : null, featureId);
    }

    Object token() {
        return mToken;
    }

    int featureId() {
        return mFeatureId;
    }

    synchronized boolean isClosed() {
        return mClosed;
    }

    synchronized SurfaceControl surfaceLeash() {
        if (mLeash == null || mLeashReleased) {
            throw new IllegalStateException(
                    "task display area has no retained surface leash");
        }
        return mLeash;
    }

    /** Controls whether child activity requests may rotate this desktop area. */
    void setIgnoreOrientationRequest(
            final Object service,
            final boolean ignore) throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        windowing.setIgnoreOrientationRequest(
                transaction, mToken, ignore);
        ShellWindowTransitionExecutor.applySynchronized(
                service, transactionClass, transaction);
    }

    /** Returns the plane's application to the default workspace at teardown. */
    void detachChildTask(final Object service, final int displayId, final int taskId)
            throws ReflectiveOperationException {
        final Object task = HiddenTaskApi.findTask(service, displayId, taskId);
        if (task == null || HiddenTaskApi.getTaskDisplayAreaFeatureId(task) != mFeatureId) {
            return;
        }
        final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        final Object transaction = windowing.newTransaction();
        windowing.reparent(transaction, HiddenTaskApi.getTaskToken(task), null, true);
        ShellWindowTransitionExecutor.applySynchronized(
                service, windowing.transactionClass(), transaction);
        Log.i(TAG, "detached task=" + taskId + " from feature=" + mFeatureId);
    }

    synchronized boolean closeIfEmpty(
            final Object service,
            final int displayId) {
        return closeIfOnlyOwnedChildren(
                service,
                displayId,
                java.util.Collections.<Integer>emptySet());
    }

    /**
     * Deletes this area when its only remaining tasks are disposable
     * infrastructure owned by the caller.
     *
     * <p>Organizer-created task areas remove non-standard roots, such as a
     * HOME backstop, as part of their framework teardown. Keeping that work
     * inside {@code deleteTaskDisplayArea()} avoids an intermediate hierarchy
     * in which the child task is gone but its nested area is still attached.
     */
    synchronized boolean closeIfOnlyOwnedChildren(
            final Object service,
            final int displayId,
            final Collection<Integer> removableTaskIds) {
        if (mClosed) {
            return true;
        }
        try {
            final List<Integer> childTaskIds = childTaskIds(
                    service, displayId);
            if (removableTaskIds == null
                    || !removableTaskIds.containsAll(childTaskIds)) {
                Log.w(TAG, "refusing to remove task display area with"
                        + " unowned children feature=" + mFeatureId
                        + " tasks=" + childTaskIds);
                return false;
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not verify task display area feature="
                    + mFeatureId, error);
            return false;
        }
        final Throwable directFailure;
        try {
            final Class<?> tokenClass = FrameworkRuntime.current()
                    .windowing().tokenClass();
            mOrganizer.getClass().getMethod(
                    "deleteTaskDisplayArea", tokenClass)
                    .invoke(mOrganizer, mToken);
            mClosed = true;
            releaseRetainedLeash();
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            directFailure = error;
        }

        // Some vendor implementations clear the organizer before failing to
        // remove an empty area. Re-registering its unique runtime feature ID
        // restores ownership so unregister can complete the same framework
        // cleanup instead of leaving an empty area in the task hierarchy.
        try {
            recoverOrphanedArea();
            mClosed = true;
            releaseRetainedLeash();
            Log.w(TAG, "recovered task display area feature=" + mFeatureId
                    + " after direct removal failed: "
                    + usefulMessage(directFailure));
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            error.addSuppressed(directFailure);
            Log.w(TAG, "cannot remove task display area feature="
                    + mFeatureId, error);
            return false;
        }
    }

    private List<Integer> childTaskIds(
            final Object service,
            final int displayId) throws ReflectiveOperationException {
        if (service == null || displayId < 0) {
            throw new IllegalArgumentException(
                    "task display area inspection requires a display");
        }
        final List<Integer> taskIds = new ArrayList<>();
        for (final Object task : HiddenTaskApi.getTasks(service, displayId)) {
            // Android may populate every organizer area with HOME. These
            // system roots are removed by deleteTaskDisplayArea itself, not
            // migrated like application tasks or finished ahead of teardown.
            if (HiddenTaskApi.requireTaskDisplayAreaFeatureId(task) == mFeatureId
                    && HiddenTaskApi.getTaskActivityType(task)
                            != FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME) {
                taskIds.add(Integer.valueOf(
                        HiddenTaskApi.getTaskId(task)));
            }
        }
        return taskIds;
    }

    private void recoverOrphanedArea() throws ReflectiveOperationException {
        final Class<?> organizerClass = Class.forName(
                "android.window.DisplayAreaOrganizer");
        final Executor directExecutor = Runnable::run;
        final Object organizer = organizerClass.getConstructor(Executor.class)
                .newInstance(directExecutor);
        final Object appeared = organizerClass.getMethod(
                "registerOrganizer", Integer.TYPE)
                .invoke(organizer, Integer.valueOf(mFeatureId));
        if (appeared instanceof List<?>) {
            for (final Object area : (List<?>) appeared) {
                releaseLeash(area);
            }
        }
        organizerClass.getMethod("unregisterOrganizer").invoke(organizer);
    }

    private static String usefulMessage(final Throwable error) {
        final Throwable cause = FailureDiagnostics.deepest(error);
        final String message = cause.getMessage();
        return message == null || message.trim().isEmpty()
                ? cause.getClass().getSimpleName() : message;
    }

    private static void releaseLeash(final Object appeared) {
        try {
            releaseSurface(surfaceLeashOf(appeared));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // No caller retains the organizer surface handle.
        }
    }

    private synchronized void releaseRetainedLeash() {
        if (mLeash == null || mLeashReleased) {
            return;
        }
        releaseSurface(mLeash);
        mLeashReleased = true;
    }

    private static SurfaceControl surfaceLeashOf(final Object appeared)
            throws ReflectiveOperationException {
        return (SurfaceControl) appeared.getClass().getMethod("getLeash").invoke(appeared);
    }

    private static void releaseSurface(final SurfaceControl leash) {
        if (leash == null) {
            return;
        }
        try {
            leash.release();
        } catch (RuntimeException ignored) {
            // Releasing a local SurfaceControl handle is best-effort.
        }
    }
}
