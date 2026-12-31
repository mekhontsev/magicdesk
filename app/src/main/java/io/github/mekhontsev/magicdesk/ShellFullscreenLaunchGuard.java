package io.github.mekhontsev.magicdesk;

import android.content.Intent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Protects Android's Task-only next-sibling lookup before ActivityStarter uses it. */
final class ShellFullscreenLaunchGuard implements ShellActivityStartController.Listener {
    static final class Boundary {
        final int areaId;
        final Object areaToken;
        final int separatorId;
        final Object separatorToken;

        Boundary(final int areaId, final Object areaToken,
                final int separatorId, final Object separatorToken) {
            this.areaId = areaId;
            this.areaToken = areaToken;
            this.separatorId = separatorId;
            this.separatorToken = separatorToken;
        }
    }

    private record State(Object service, int displayId, List<Boundary> boundaries) { }

    // The owner may be holding its monitor while ATMS calls activityStarting.
    // This callback must neither enter that monitor nor await a transition/draw.
    private volatile State mState = new State(null, -1, List.of());

    void add(final Object service, final int displayId, final Boundary boundary) {
        final List<Boundary> boundaries = new ArrayList<>(mState.boundaries());
        boundaries.removeIf(previous -> previous.areaId == boundary.areaId);
        boundaries.add(boundary);
        mState = new State(service, displayId, List.copyOf(boundaries));
    }

    void remove(final int areaId) {
        final State state = mState;
        mState = new State(state.service(), state.displayId(),
                state.boundaries().stream().filter(b -> b.areaId != areaId).toList());
    }

    void clear() {
        mState = new State(null, -1, List.of());
    }

    @Override
    public boolean onActivityStarting(final Intent intent, final String packageName) {
        final State state = mState;
        try {
            protect(state);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            final String message = "fullscreen launch boundary unavailable display=" + state.displayId()
                    + " package=" + packageName;
            final var rejection = new ShellActivityStartController.StartRejectedException(
                    message + ": " + error.getMessage(), error);
            if (ShellActivityLaunchScope.rejectOnDisplay(intent, packageName, state.displayId(), rejection)) {
                throw rejection;
            }
            // This system-wide callback has no destination. Report a failed repair,
            // but do not let one workspace block unrelated phone/system launches.
            throw new IllegalStateException(message, error);
        }
    }

    void protect() throws ReflectiveOperationException {
        protect(mState);
    }

    private void protect(final State state) throws ReflectiveOperationException {
        if (state.boundaries().isEmpty()) { return; }
        final var roots = FrameworkTaskSnapshotSource.readRoots(state.service(), state.displayId());
        final List<Integer> order = repairOrder(roots, state.boundaries());
        if (order.isEmpty()) { return; }
        final Map<Integer, Object> tokens = new LinkedHashMap<>();
        for (final Boundary boundary : state.boundaries()) {
            tokens.put(-boundary.areaId, boundary.areaToken);
            tokens.put(boundary.separatorId, boundary.separatorToken);
        }
        for (final var root : roots) {
            if (root.areaId() == TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()
                    && !tokens.containsKey(root.taskId())) {
                tokens.put(root.taskId(), root.token());
            }
        }
        final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        final Object transaction = windowing.newTransaction();
        for (int index = order.size() - 1; index >= 0; index--) {
            windowing.reorder(transaction, tokens.get(order.get(index)), true, false);
        }
        if (state != mState) {
            throw new IllegalStateException("fullscreen boundary ownership changed during launch");
        }
        // One nested Binder submission, no callback/event wait and no focus operation.
        ShellWindowTransitionExecutor.applyAtomic(
                state.service(), windowing.transactionClass(), transaction);
    }

    /** Top-first prefix to raise (root/negative-area IDs); empty means adjacency is safe. */
    static List<Integer> repairOrder(final List<FrameworkTaskSnapshotSource.RootEntry> roots,
            final List<Boundary> boundaries) {
        final Map<Integer, Boundary> byArea = new LinkedHashMap<>();
        final Map<Integer, FrameworkTaskSnapshotSource.RootEntry> byTask = new LinkedHashMap<>();
        for (final Boundary boundary : boundaries) { byArea.put(boundary.areaId, boundary); }
        final List<Integer> current = new ArrayList<>();
        for (final FrameworkTaskSnapshotSource.RootEntry root : roots) {
            byTask.put(root.taskId(), root);
            if (byArea.containsKey(root.areaId())) {
                final Integer id = -root.areaId();
                if (!current.contains(id)) { current.add(id); }
            } else if (root.areaId()
                    == TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()) {
                current.add(root.taskId());
            }
        }
        final Map<Integer, Integer> separators = new LinkedHashMap<>();
        for (final Boundary boundary : boundaries) {
            // An area can disappear with its display. Never recreate or move its
            // migrated separator on another display from an in-flight callback.
            if (!current.contains(-boundary.areaId)) { continue; }
            final FrameworkTaskSnapshotSource.RootEntry separator = byTask.get(boundary.separatorId);
            if (separator == null || separator.areaId()
                    != TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()) {
                throw new IllegalStateException("fullscreen separator task=" + boundary.separatorId
                        + " for area=" + boundary.areaId + (separator == null ? " is absent"
                                : " observed in area=" + separator.areaId()));
            }
            separators.put(-boundary.areaId, boundary.separatorId);
        }
        final List<Integer> desired = new ArrayList<>();
        for (final Integer id : current) {
            if (separators.containsValue(id)) { continue; }
            desired.add(id);
            final Integer separator = separators.get(id);
            if (separator != null) { desired.add(separator); }
        }
        // A raise can select a task even when it leaves the final order unchanged.
        // Keep the longest already ordered suffix in place, skipping the roots
        // that will be raised out of it. Only the remaining prefix needs a WCT.
        int count = desired.size();
        for (int i = current.size() - 1; i >= 0 && count > 0; i--) {
            if (current.get(i).equals(desired.get(count - 1))) count--;
        }
        return count == 0 ? List.of() : desired.subList(0, count);
    }
}
