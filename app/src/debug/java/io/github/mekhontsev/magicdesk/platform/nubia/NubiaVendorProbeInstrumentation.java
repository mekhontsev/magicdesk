package io.github.mekhontsev.magicdesk.platform.nubia;

import io.github.mekhontsev.magicdesk.BoundedProcessRunner;
import io.github.mekhontsev.magicdesk.DesktopWindowingProperties;
import io.github.mekhontsev.magicdesk.ShellAccess;


import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.provider.Settings;
import android.system.Os;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Exercises narrowly scoped Nubia APIs, retaining each operation's production identity.
 *
 * <p>This instrumentation is debug-only. Mutating tests must always restore the
 * original value before returning.
 */
public final class NubiaVendorProbeInstrumentation extends Instrumentation {
    private static final String DESKTOP_RESTRICTIONS_PROPERTY =
            DesktopWindowingProperties.Property.DEVICE_RESTRICTIONS.key;
    private static final String REDMAGIC_SERVICE = "redmagic.app.manager";
    private static final String SCENE_GET_TEMPERATURE_TRANSACTION = "38";
    private static final String SCENE_GET_FOREGROUND_TRANSACTION = "39";
    private static final String SCENE_GET_VISIBLE_TRANSACTION = "41";
    private static final String SCENE_GET_SMALL_WINDOWS_TRANSACTION = "42";
    private static final String SCENE_GET_CURRENT_TRANSACTION = "62";
    private static final String BACKLIGHT_GET_NIT_TRANSACTION = "3";
    private static final String BACKLIGHT_GET_LEVEL_TRANSACTION = "4";
    private static final long COMMAND_TIMEOUT_MILLIS = 5_000L;
    private static final int MAX_OUTPUT_BYTES = 32 * 1024;

    private boolean mAllowMutation;

    @Override
    public void onCreate(final Bundle arguments) {
        super.onCreate(arguments);
        mAllowMutation = arguments != null
                && "true".equals(arguments.getString("allow_mutation"));
        start();
    }

    @Override
    public void onStart() {
        final Thread thread = new Thread(() -> {
            try {
                runProbe();
            } catch (InterruptedException | RuntimeException error) {
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                final Bundle result = new Bundle();
                result.putString("probe_failure", failure(error));
                finish(Activity.RESULT_CANCELED, result);
            }
        }, "MagicDeskNubiaVendorProbe");
        thread.setDaemon(true);
        thread.start();
    }

    private void runProbe() throws InterruptedException {
        final Bundle result = new Bundle();
        boolean success = true;
        result.putString("identity", identity());

        try {
            result.putString("property_read", probePropertyRead());
        } catch (IOException error) {
            success = false;
            result.putString("property_read", failure(error));
        }

        if (mAllowMutation) {
            try {
                result.putString("property_mutation", probePropertyMutation());
            } catch (IOException error) {
                success = false;
                result.putString("property_mutation", failure(error));
            }
            try {
                result.putString(
                        "caption_visibility_mutation",
                        probeCaptionVisibilityMutation());
            } catch (IOException error) {
                success = false;
                result.putString(
                        "caption_visibility_mutation",
                        failure(error));
            }
        } else {
            result.putString("property_mutation", "skipped");
            result.putString("caption_visibility_mutation", "skipped");
        }

        try {
            result.putString("scene_state", probeSceneState());
        } catch (IOException error) {
            success = false;
            result.putString("scene_state", failure(error));
        }

        try {
            result.putString("scene_callback", probeSceneCallback());
        } catch (IOException error) {
            success = false;
            result.putString("scene_callback", failure(error));
        }

        try {
            result.putString("backlight_state", probeBacklightState());
        } catch (IOException error) {
            success = false;
            result.putString("backlight_state", failure(error));
        }

        result.putString("global_setting_write", probeGlobalSettingWrite());

        finish(success ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private static String identity() {
        String selinux = "unavailable";
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        new FileInputStream("/proc/self/attr/current"),
                        StandardCharsets.UTF_8))) {
            final String value = reader.readLine();
            if (value != null && !value.isBlank()) {
                selinux = value.trim();
            }
        } catch (IOException ignored) {
            // UID still distinguishes this process from the privileged service.
        }
        return "uid=" + Os.getuid() + " gid=" + Os.getgid()
                + " selinux=" + selinux;
    }

    private static String probePropertyRead()
            throws IOException, InterruptedException {
        final CommandResult property = command(
                "/system/bin/getprop",
                DESKTOP_RESTRICTIONS_PROPERTY);
        final CommandResult binder = command(
                "/system/bin/service",
                "call",
                REDMAGIC_SERVICE,
                "3",
                "s16",
                DESKTOP_RESTRICTIONS_PROPERTY,
                "s16",
                "unavailable");
        return "value=" + property.requireSuccess().trim()
                + " binder_exit=" + binder.exitCode
                + " binder_reply=" + oneLine(binder.output);
    }

    private static String probePropertyMutation()
            throws IOException, InterruptedException {
        final DesktopWindowingProperties.Property property =
                DesktopWindowingProperties.Property.DEVICE_RESTRICTIONS;
        final String original = DesktopWindowingProperties.read(property);
        final NubiaWindowingDriver windowing = new NubiaWindowingDriver();
        final String writerIdentity = ShellAccess.run("/system/bin/id").trim();
        if (!"true".equals(original) && !"false".equals(original)) {
            throw new IOException("unexpected original value: " + original);
        }
        final String temporary = "true".equals(original) ? "false" : "true";
        String observed = "";
        IOException failure = null;
        try {
            windowing.setDeviceRestrictionsEnabled("true".equals(temporary));
            observed = DesktopWindowingProperties.read(property);
            if (!temporary.equals(observed)) {
                throw new IOException(
                        "write did not take effect: expected=" + temporary
                                + " observed=" + observed);
            }
        } catch (IOException error) {
            failure = error;
        } finally {
            try {
                windowing.setDeviceRestrictionsEnabled("true".equals(original));
                final String restored =
                        DesktopWindowingProperties.read(property);
                if (!original.equals(restored)) {
                    throw new IOException(
                            "restore failed: expected=" + original
                                    + " observed=" + restored);
                }
            } catch (IOException restoreError) {
                if (failure != null) {
                    restoreError.addSuppressed(failure);
                }
                throw restoreError;
            }
        }
        if (failure != null) {
            throw failure;
        }
        return "writer=" + writerIdentity + " changed=" + original + "->" + observed
                + " restored=" + original;
    }

    private static String probeCaptionVisibilityMutation()
            throws IOException {
        final java.util.Set<NubiaCaptionVisibilityManager.Transport> original =
                NubiaCaptionVisibilityManager.ownedTransportsForDiagnostics();
        IOException failure = null;
        try {
            if (!NubiaCaptionVisibilityManager.setTransports(java.util.Set.of(
                    NubiaCaptionVisibilityManager.Transport.WIRELESS))) {
                throw new IOException("could not enable wireless captions");
            }
            if (!NubiaCaptionVisibilityManager.setTransports(java.util.Set.of(
                    NubiaCaptionVisibilityManager.Transport.WIRED))) {
                throw new IOException(
                        "could not restore wireless privacy or enable wired captions");
            }
            if (!NubiaCaptionVisibilityManager.setTransports(java.util.Set.of())) {
                throw new IOException("could not restore wired privacy");
            }
        } catch (IOException error) {
            failure = error;
        } finally {
            if (!NubiaCaptionVisibilityManager.setTransports(original)) {
                final IOException restoreError = new IOException(
                        "could not restore original caption transport " + original);
                if (failure != null) {
                    restoreError.addSuppressed(failure);
                }
                throw restoreError;
            }
        }
        if (failure != null) {
            throw failure;
        }
        return "changed=wireless,wired restored="
                + original.toString().toLowerCase(java.util.Locale.ROOT);
    }

    private static String probeSceneState()
            throws IOException, InterruptedException {
        final CommandResult temperature = command(
                "/system/bin/service",
                "call",
                "scenedecision",
                SCENE_GET_TEMPERATURE_TRANSACTION);
        final CommandResult scene = command(
                "/system/bin/service",
                "call",
                "scenedecision",
                SCENE_GET_CURRENT_TRANSACTION);
        final CommandResult foreground = command(
                "/system/bin/service",
                "call",
                "scenedecision",
                SCENE_GET_FOREGROUND_TRANSACTION);
        final CommandResult visible = command(
                "/system/bin/service",
                "call",
                "scenedecision",
                SCENE_GET_VISIBLE_TRANSACTION);
        final CommandResult smallWindows = command(
                "/system/bin/service",
                "call",
                "scenedecision",
                SCENE_GET_SMALL_WINDOWS_TRANSACTION);
        return "temperature_exit=" + temperature.exitCode
                + " temperature_reply=" + oneLine(temperature.output)
                + " scene_exit=" + scene.exitCode
                + " scene_reply=" + oneLine(scene.output)
                + " foreground_exit=" + foreground.exitCode
                + " foreground_reply=" + oneLine(foreground.output)
                + " visible_exit=" + visible.exitCode
                + " visible_reply=" + oneLine(visible.output)
                + " small_windows_exit=" + smallWindows.exitCode
                + " small_windows_reply=" + oneLine(smallWindows.output);
    }

    private static String probeBacklightState()
            throws IOException, InterruptedException {
        final CommandResult nit = command(
                "/system/bin/service",
                "call",
                "zte_backlight",
                BACKLIGHT_GET_NIT_TRANSACTION);
        final CommandResult backlight = command(
                "/system/bin/service",
                "call",
                "zte_backlight",
                BACKLIGHT_GET_LEVEL_TRANSACTION);
        return "nit_exit=" + nit.exitCode
                + " nit_reply=" + oneLine(nit.output)
                + " backlight_exit=" + backlight.exitCode
                + " backlight_reply=" + oneLine(backlight.output);
    }

    private String probeSceneCallback()
            throws IOException, InterruptedException {
        final String apk = getTargetContext().getApplicationInfo().sourceDir;
        final ProcessBuilder builder = new ProcessBuilder(
                "/system/bin/app_process",
                "/",
                "io.github.mekhontsev.magicdesk.platform.nubia."
                        + "NubiaSceneCallbackProbeCommand");
        builder.environment().put("CLASSPATH", apk);
        final CommandResult result = run(builder);
        return "exit=" + result.exitCode
                + " output=" + oneLine(result.output);
    }

    String probeGlobalSettingWrite() {
        if (!mAllowMutation) {
            return "skipped";
        }
        final Context context = getTargetContext().getApplicationContext();
        final String key = "enable_freeform_support";
        final String original = Settings.Global.getString(
                context.getContentResolver(), key);
        try {
            final boolean changed = Settings.Global.putString(
                    context.getContentResolver(), key, original);
            return "unexpectedly_allowed=" + changed;
        } catch (SecurityException error) {
            return "denied=" + oneLine(String.valueOf(error.getMessage()));
        }
    }

    private static CommandResult command(final String... command)
            throws IOException, InterruptedException {
        return run(new ProcessBuilder(command));
    }

    private static CommandResult run(final ProcessBuilder builder)
            throws IOException, InterruptedException {
        builder.redirectErrorStream(true);
        final BoundedProcessRunner.Result result = BoundedProcessRunner.run(
                builder.start(),
                COMMAND_TIMEOUT_MILLIS,
                MAX_OUTPUT_BYTES);
        return new CommandResult(result.exitCode, result.output);
    }

    private static String oneLine(final String value) {
        return value.trim().replace('\n', ' ').replace('\r', ' ');
    }

    private static String failure(final Throwable error) {
        final String message = error.getMessage();
        return "failed: " + error.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static final class CommandResult {
        final int exitCode;
        final String output;

        CommandResult(final int exitCode, final String output) {
            this.exitCode = exitCode;
            this.output = output;
        }

        String requireSuccess() throws IOException {
            if (exitCode != 0) {
                throw new IOException(
                        "command exited " + exitCode + ": " + oneLine(output));
            }
            return output;
        }
    }
}
