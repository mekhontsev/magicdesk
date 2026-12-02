package io.github.mekhontsev.magicdesk;

import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** The distribution/profile matrix published by the installer recipe bundled in this APK. */
final class LinuxInstallCatalog {
    static final String ASSET = "linux/install_linux.sh";
    static final List<String> GUI_ORDER = List.of("apps", "xfce", "plasma", "weston", "gnome", "none");

    record Distribution(String id, String version, List<String> gui, String defaultGui,
            String defaultGpu, String defaultFonts, boolean options) {
        Distribution {
            gui = List.copyOf(gui);
            if (!gui.contains(defaultGui)) throw new IllegalArgumentException("Default GUI is unavailable: " + id);
        }
    }

    record Catalog(int minimumVersionCode, List<Distribution> distributions, List<String> stages) {
        Catalog { distributions = List.copyOf(distributions); stages = List.copyOf(stages); }
        Distribution find(String id) {
            for (Distribution distribution : distributions) if (distribution.id().equals(id)) return distribution;
            return null;
        }
    }

    private LinuxInstallCatalog() { }

    /** Runs the bundled recipe's read-only listing as the app UID; no executor or privilege is involved. */
    static Catalog load(Context context) throws IOException, InterruptedException {
        final Path script = extract(context);
        final var result = BoundedProcessRunner.run(new ProcessBuilder("/system/bin/sh", script.toString(), "--list-json")
                .redirectErrorStream(true).start(), 15_000, 64 * 1024);
        if (result.exitCode != 0) throw new IOException("Installer listing failed: " + result.output.trim());
        try {
            return parse(result.output);
        } catch (org.json.JSONException | IllegalArgumentException error) {
            throw new IOException("Invalid installer listing", error);
        }
    }

    private static Path extract(Context context) throws IOException {
        final Path target = context.getCacheDir().toPath().resolve("install_linux.sh");
        final Path temporary = Files.createTempFile(context.getCacheDir().toPath(), ".install-linux-", ".tmp");
        try (InputStream input = context.getAssets().open(ASSET)) {
            Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return target;
    }

    static Catalog parse(String json) throws org.json.JSONException {
        final var root = new org.json.JSONObject(json.trim());
        if (root.getInt("format") != 1) throw new IllegalArgumentException("Unsupported installer listing format");
        final var items = root.getJSONArray("distributions");
        final var distributions = new ArrayList<Distribution>();
        for (int i = 0; i < items.length(); i++) {
            final var item = items.getJSONObject(i);
            final var profiles = item.getJSONArray("gui");
            final var gui = new ArrayList<String>();
            for (int j = 0; j < profiles.length(); j++) gui.add(profiles.getString(j));
            gui.sort(java.util.Comparator.comparingInt(GUI_ORDER::indexOf));
            distributions.add(new Distribution(item.getString("id"), item.getString("version"), gui,
                    item.getString("defaultGui"), item.getString("defaultGpu"), item.getString("defaultFonts"),
                    item.getBoolean("options")));
        }
        final var stageItems = root.getJSONArray("stages");
        final var stages = new ArrayList<String>();
        for (int i = 0; i < stageItems.length(); i++) stages.add(stageItems.getString(i));
        return new Catalog(root.getInt("minimumVersionCode"), distributions, stages);
    }

    /** Matches the installer's own name validation so the wizard rejects it before starting. */
    static boolean validName(String name) {
        return name != null && name.length() <= 64 && name.matches("[A-Za-z0-9][A-Za-z0-9_.-]*");
    }

    static boolean validUser(String user) {
        return user == null || user.isEmpty() || user.matches("[a-z_][a-z0-9_-]{0,30}") && !user.equals("root");
    }

    static boolean validPackages(String packages) {
        return packages == null || packages.isBlank()
                || packages.trim().matches("[A-Za-z0-9][A-Za-z0-9+_.-]*( +[A-Za-z0-9][A-Za-z0-9+_.-]*)*");
    }
}
