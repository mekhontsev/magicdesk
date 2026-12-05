package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/** Identifies either an Android logical display or a SurfaceFlinger output. */
final class DisplayCaptureSource {
    final int logicalDisplayId;
    final String physicalDisplayId;

    private DisplayCaptureSource(
            final int logicalDisplayId,
            final String physicalDisplayId) {
        if (logicalDisplayId < 0) {
            throw new IllegalArgumentException("invalid logical display id");
        }
        if (physicalDisplayId != null && !isPhysicalId(physicalDisplayId)) {
            throw new IllegalArgumentException("invalid physical display id");
        }
        this.logicalDisplayId = logicalDisplayId;
        this.physicalDisplayId = physicalDisplayId;
    }

    static DisplayCaptureSource logical(final int displayId) {
        return new DisplayCaptureSource(displayId, null);
    }

    static String physicalIdFromSystem(String uniqueId) throws IOException {
        String id = uniqueId != null && uniqueId.startsWith("local:") ? uniqueId.substring(6) : null;
        if (!isPhysicalId(id)) throw new IOException("display has no physical capture ID: " + uniqueId);
        return id;
    }

    static boolean isPhysicalId(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++)
            if (value.charAt(i) < '0' || value.charAt(i) > '9') return false;
        return true;
    }

    static DisplayCaptureSource physical(
            final int logicalDisplayId,
            final String physicalDisplayId) {
        if (physicalDisplayId == null || physicalDisplayId.isEmpty()) {
            throw new IllegalArgumentException("physical display id is required");
        }
        return new DisplayCaptureSource(logicalDisplayId, physicalDisplayId);
    }

    static DisplayCaptureSource parse(final String value) {
        if (value == null || value.length() < 3 || value.charAt(1) != ':') {
            throw new IllegalArgumentException("invalid display capture source");
        }
        if (value.charAt(0) == 'l') {
            return logical(Integer.parseInt(value.substring(2)));
        }
        if (value.charAt(0) == 'p') {
            final String[] ids = value.substring(2).split(",", -1);
            if (ids.length != 2) {
                throw new IllegalArgumentException(
                        "invalid physical display capture source");
            }
            return physical(Integer.parseInt(ids[0]), ids[1]);
        }
        throw new IllegalArgumentException("invalid display capture source");
    }

    boolean isPhysical() {
        return physicalDisplayId != null;
    }

    String commandArgument() {
        return isPhysical()
                ? "p:" + logicalDisplayId + "," + physicalDisplayId
                : "l:" + logicalDisplayId;
    }
}
