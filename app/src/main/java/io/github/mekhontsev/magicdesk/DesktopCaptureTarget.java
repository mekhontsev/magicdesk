package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/** Resolves the active desktop to the exact display to capture. */
final class DesktopCaptureTarget {
    final int desktopDisplayId;
    final String uniqueId;

    private DesktopCaptureTarget(
            final int desktopDisplayId,
            final String uniqueId) {
        this.desktopDisplayId = desktopDisplayId;
        this.uniqueId = uniqueId;
    }

    static DesktopCaptureTarget resolve(final int desktopDisplayId) throws IOException {
        if (desktopDisplayId < 0) {
            throw new IOException("no active desktop display");
        }
        final DisplayCaptureSource source;
        try {
            source = sourceForWorkspace(
                    desktopDisplayId);
        } catch (IllegalArgumentException | IllegalStateException error) {
            throw new IOException(error.getMessage(), error);
        }
        return new DesktopCaptureTarget(desktopDisplayId, DesktopDisplayCatalog.systemUniqueId(source.logicalDisplayId));
    }

    static DisplayCaptureSource sourceForWorkspace(final int workspaceDisplayId) {
        if (BuiltInWindowRegistry.composed(workspaceDisplayId, null) != null)
            return DisplayCaptureSource.logical(workspaceDisplayId);
        final DesktopDisplayTarget target = workspaceDisplayId == 0
                ? DesktopDisplayTarget.phone()
                : DesktopRuntimeBridge.getDesktopTarget(workspaceDisplayId);
        if (target == null) {
            throw new IllegalStateException("desktop workspace is unavailable: " + workspaceDisplayId);
        }
        return sourceFor(target);
    }

    static DisplayCaptureSource sourceFor(final DesktopDisplayTarget target) {
        return DisplayCaptureSource.logical(target.workspaceDisplayId);
    }

    String diagnosticDetail() {
        return "desktopDisplay=" + desktopDisplayId
                + ", uniqueId=" + uniqueId;
    }
}
