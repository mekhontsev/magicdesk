package io.github.mekhontsev.magicdesk;

import android.view.SurfaceControl;
import java.util.Collection;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Commits fullscreen-plane surfaces inside the standard task workspace. */
final class ShellDesktopSurfaceOrder {
    private boolean mHomeHost = true;
    private Object mService;
    private int mDisplayId = -1;
    private ShellDesktopTaskOwnership mOwnership;

    synchronized void configure(final Object service, final int displayId,
            final ShellDesktopTaskOwnership ownership, final boolean homeRole) {
        mService = service;
        mDisplayId = displayId;
        mOwnership = ownership;
        mHomeHost = homeRole;
    }

    synchronized void applyLayers(
            final Map<TaskDisplayAreaHandle, Integer> layers)
            throws ReflectiveOperationException {
        if (layers.isEmpty()) {
            return;
        }
        final int base = workspaceLayerBase(layers);
        try (var transaction = new SurfaceControl.Transaction()) {
            for (var entry : layers.entrySet()) {
                final int layer = entry.getValue();
                transaction.setLayer(entry.getKey().surfaceLeash(), layer > 0 ? base + layer : layer);
            }
            applyCommitted(transaction);
        }
    }

    private int workspaceLayerBase(final Map<TaskDisplayAreaHandle, Integer> layers)
            throws ReflectiveOperationException {
        // HOME is assigned layer zero regardless of hierarchy. A STANDARD
        // host shares native root ordering, including empty separators.
        if (mHomeHost || layers.values().stream().noneMatch(layer -> layer > 0)) return 0;
        final Set<Integer> areas = new LinkedHashSet<>();
        for (final TaskDisplayAreaHandle plane : layers.keySet()) areas.add(plane.featureId());
        return independentHostLayerBase(
                FrameworkTaskSnapshotSource.readRoots(mService, mDisplayId),
                areas, mOwnership.desktopHostTaskId());
    }

    static int independentHostLayerBase(final List<FrameworkTaskSnapshotSource.RootEntry> roots,
            final Set<Integer> planeAreas, final int hostTaskId) {
        final Set<Integer> siblings = new LinkedHashSet<>();
        for (final var root : roots) {
            if (planeAreas.contains(root.areaId())) {
                siblings.add(-root.areaId());
            } else if (root.areaId() == TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()) {
                siblings.add(root.taskId());
            }
        }
        final List<Integer> order = new ArrayList<>(siblings);
        final int host = order.indexOf(hostTaskId);
        if (host < 0) throw new IllegalStateException("desktop host is absent from root order");
        return order.size() - host - 1;
    }

    synchronized void setVisible(
            final Collection<TaskDisplayAreaHandle> planes,
            final boolean visible) throws ReflectiveOperationException {
        if (planes.isEmpty()) {
            return;
        }
        try (var transaction = new SurfaceControl.Transaction()) {
            for (final TaskDisplayAreaHandle plane : planes) {
                transaction.setVisibility(plane.surfaceLeash(), visible);
            }
            applyCommitted(transaction);
        }
    }

    private static void applyCommitted(final SurfaceControl.Transaction transaction)
            throws ReflectiveOperationException {
        ShellWindowTransitionExecutor.prepareSurfaceTransactions();
        FrameworkSurfaceCommit.apply(transaction, "Desktop surface");
    }
}
