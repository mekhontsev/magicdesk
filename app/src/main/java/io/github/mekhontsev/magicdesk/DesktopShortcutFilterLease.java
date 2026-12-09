package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.provider.Settings;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Shell-owned enablement of our key filter, preserving other accessibility services.
 *
 * <p>The journal records what MagicDesk changed. A retained filter stays enabled after its
 * session ends: some firmware warns on every newly enabled accessibility service, and the
 * filter passes all keys through while no display is routed. The journal keeps the original
 * settings until a later release without retention restores them.
 */
final class DesktopShortcutFilterLease {
    private static final ComponentName COMPONENT = new ComponentName(
            BuildConfig.APPLICATION_ID, DesktopShortcutService.class.getName());

    void acquire(final boolean retain) throws IOException {
        final JSONObject existing = readJournal();
        final Set<String> services = readServices();
        final boolean added = services.add(COMPONENT.flattenToString());
        try {
            // An earlier record keeps ownership and the settings from before MagicDesk.
            final JSONObject record = existing != null ? existing : new JSONObject()
                    .put("added", added).put("previousEnabled", nullable(get(Settings.Secure.ACCESSIBILITY_ENABLED)));
            if (added) record.put("added", true);
            writeJournal(record.put("retain", retain));
        } catch (JSONException error) {
            throw new IOException("cannot journal shortcut filter ownership", error);
        }
        if (added) writeServices(services);
        put(Settings.Secure.ACCESSIBILITY_ENABLED, "1");
    }

    /** Releases the filter unless it is retained. */
    void release() throws IOException {
        final JSONObject record = readJournal();
        if (record != null && !record.optBoolean("retain")) restore(record);
    }

    /** Changes retention of an acquired filter; without retention and a session it is restored. */
    void setRetained(final boolean retain, final boolean active) throws IOException {
        final JSONObject record = readJournal();
        if (record == null) return;
        if (retain || active) {
            try {
                writeJournal(record.put("retain", retain));
            } catch (JSONException error) {
                throw new IOException("cannot journal shortcut filter ownership", error);
            }
        } else {
            restore(record);
        }
    }

    private void restore(final JSONObject record) throws IOException {
        try {
            final Set<String> services = readServices();
            if (record.getBoolean("added") && services.remove(COMPONENT.flattenToString())) {
                writeServices(services);
            }
            final boolean otherServices = services.stream().anyMatch(
                    value -> !COMPONENT.flattenToString().equals(value));
            final String current = get(Settings.Secure.ACCESSIBILITY_ENABLED);
            if (!otherServices && "1".equals(current)) {
                put(Settings.Secure.ACCESSIBILITY_ENABLED, record.isNull("previousEnabled")
                        ? null : record.getString("previousEnabled"));
            }
            journal().delete();
        } catch (JSONException error) {
            throw new IOException("cannot restore shortcut filter settings", error);
        }
    }

    private static AtomicFile journal() throws IOException {
        return new AtomicFile(RuntimeDataPaths.journal("shortcut-filter.json").toFile());
    }

    private static JSONObject readJournal() throws IOException {
        final AtomicFile journal = journal();
        if (!journal.getBaseFile().exists()) return null;
        final byte[] bytes = journal.readFully();
        if (bytes.length > 4096) throw new IOException("oversized shortcut filter journal");
        try {
            return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (JSONException error) {
            throw new IOException("cannot read shortcut filter journal", error);
        }
    }

    private static void writeJournal(final JSONObject record) throws IOException {
        final AtomicFile journal = journal();
        FileOutputStream stream = null;
        try {
            stream = journal.startWrite();
            stream.write(record.toString().getBytes(StandardCharsets.UTF_8));
            journal.finishWrite(stream);
        } catch (IOException error) {
            if (stream != null) journal.failWrite(stream);
            throw new IOException("cannot journal shortcut filter ownership", error);
        }
    }

    private static Object nullable(final String value) {
        return value == null ? JSONObject.NULL : value;
    }

    private Set<String> readServices() throws IOException {
        final Set<String> result = new LinkedHashSet<>();
        final String raw = get(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (raw != null) {
            for (final String value : raw.split(":")) {
                final ComponentName component = ComponentName.unflattenFromString(value);
                if (!value.isEmpty()) result.add(component == null
                        ? value : component.flattenToString());
            }
        }
        return result;
    }

    private void writeServices(final Set<String> services) throws IOException {
        put(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, String.join(":", services));
    }

    private void put(final String key, final String value) throws IOException {
        if (value == null) command("delete", "secure", key);
        else command("put", "secure", key, value);
    }

    private String get(final String key) throws IOException {
        final String value = command("get", "secure", key).trim();
        return "null".equals(value) ? null : value;
    }

    private String command(final String... args) throws IOException {
        // A UserService's ContentResolver can retain the APK's attribution.
        // Android's settings command creates its own UID-matched framework client.
        final java.util.ArrayList<String> command = new java.util.ArrayList<>();
        command.add("/system/bin/settings");
        java.util.Collections.addAll(command, args);
        try {
            final BoundedProcessRunner.Result result = BoundedProcessRunner.run(
                    new ProcessBuilder(command).redirectErrorStream(true).start(),
                    5_000L, 16 * 1024);
            if (result.exitCode != 0 || result.truncated) {
                throw new IOException("shortcut settings command failed: " + result.output);
            }
            return result.output;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("shortcut settings command interrupted", error);
        }
    }
}
