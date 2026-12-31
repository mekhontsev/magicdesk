package io.github.mekhontsev.magicdesk;

/** Platform access to optional Android desktop windowing configuration. */
public interface PlatformWindowingDriver {
    /** Optional task-local exemption from firmware limits on simultaneous windows. */
    interface FreeformMultiplicity {
        boolean canClaim(Object task) throws ReflectiveOperationException;
        String describe(Object task);
        void setExempt(Object transaction, Object token, boolean exempt)
                throws ReflectiveOperationException;
    }

    default FreeformMultiplicity freeformMultiplicity() { return null; }

    /** Read-only scale supplied with TaskInfo; NaN means unavailable, not identity. */
    default float taskScale(Object task) { return 1f; }

    /** A read-only scale cannot drive placement. REFLOW accepts unit scale but
     * native resize can restore the firmware's base content size on release. */
    enum ScalePolicy { NONE, RETAIN, REFLOW }
    default ScalePolicy scalePolicy() { return ScalePolicy.NONE; }
    default boolean hasScaledWindows() { return scalePolicy() != ScalePolicy.NONE; }
    default boolean prefersUnitScale() { return scalePolicy() == ScalePolicy.REFLOW; }

    /** A root leaving an organizer can lose its mode override during reparent. */
    default boolean resetsModeOnReparent() { return false; }

    interface TaskScalePeer {
        float read() throws ReflectiveOperationException;
        void request(float scale) throws ReflectiveOperationException;
    }

    /** Null when the WM transaction owns decorations too. A missing required peer must throw. */
    default TaskScalePeer taskScalePeer(int taskId) throws ReflectiveOperationException {
        return null;
    }

    /** Preserve explicit geometry against firmware recalculation in the bounds transaction. */
    default void prepareTaskGeometry(Object transaction, Object token, float scale)
            throws ReflectiveOperationException { }

    default String geometryDiagnostic() { return "identity"; }

    /** Whether ordinary application windows may outlive any managed Desktop. */
    default boolean supportsIndependentFreeform() { return true; }

    String restrictionsPropertyKey();

    String roundedCornersPropertyKey();

    default boolean canChangeDeviceRestrictions() { return false; }

    default boolean deviceRestrictionsEnabled() throws java.io.IOException {
        throw new java.io.IOException("desktop device restrictions are not configurable");
    }

    /** Explicit user action: unlike optional setup, a rejected write must propagate. */
    default void setDeviceRestrictionsEnabled(boolean enabled) throws java.io.IOException {
        throw new java.io.IOException("desktop device restrictions are not configurable");
    }

    /** Returns whether a verified property change requires a restart. */
    boolean configure(
            boolean restrictionsDisabled,
            boolean roundedCornersDisabled);

    void restoreDefaults();
}
