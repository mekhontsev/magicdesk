package io.github.mekhontsev.magicdesk;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The recipe catalog of the latest ShrootKit release. ShrootKit remains the only installer: this
 * class downloads it into the selected executor's home, as the documented console command does,
 * and reads the catalog that the release publishes with {@code --list-json}.
 */
final class LinuxInstallCatalog {
    static final String RELEASE_URL =
            "https://github.com/mekhontsev/shrootkit/releases/latest/download/shrootkit";
    static final int FORMAT = 1;
    static final List<String> GUI_ORDER = List.of("apps", "xfce", "plasma", "weston", "gnome", "none");
    private static final int LISTING_LIMIT_BYTES = 256 * 1024;

    record Distribution(String id, String version, String description, List<String> gui,
            String defaultGui, String defaultGpu, boolean packageOptions) {
        Distribution {
            gui = List.copyOf(gui);
            if (!gui.contains(defaultGui)) {
                throw new IllegalArgumentException("Default GUI is unavailable: " + id);
            }
        }
    }

    record Catalog(List<Distribution> distributions) {
        Catalog {
            distributions = List.copyOf(distributions);
            if (distributions.isEmpty()) throw new IllegalArgumentException("The catalog lists no distribution");
        }

        Distribution find(String id) {
            for (Distribution distribution : distributions) if (distribution.id().equals(id)) return distribution;
            return null;
        }
    }

    interface Callback { void loaded(Catalog catalog, Throwable error); }

    private LinuxInstallCatalog() { }

    /** Where the executor keeps ShrootKit, the same {@code ~/shrootkit} that the console uses. */
    static String installer(CommandExecution execution) {
        return execution.home + "/shrootkit";
    }

    /** MagicDesk's own curl, which the User and Shell consoles also use, verifying Android's CAs. */
    static String curl(android.content.Context context) {
        return context.getApplicationInfo().nativeLibraryDir + "/libmagicdesk_curl.so";
    }

    /** Replaces {@code installer} with the latest release only after a complete download. */
    static String downloadCommand(String curl, String installer) {
        final String target = ShellCommandLine.quote(installer);
        return "part=" + target + ".download.$$; "
                + ShellCommandLine.quote(curl) + " -fsSL --proto '=https' --proto-redir '=https' -o \"$part\" "
                + ShellCommandLine.quote(RELEASE_URL) + " || { s=$?; rm -f \"$part\"; exit $s; }; "
                + "mv -f \"$part\" " + target;
    }

    static String listCommand(String curl, String shell, String installer) {
        return downloadCommand(curl, installer) + " && exec " + ShellCommandLine.quote(shell) + " "
                + ShellCommandLine.quote(installer) + " --list-json";
    }

    /** Downloads ShrootKit as the executor's identity and reads its catalog; the result arrives off the UI thread. */
    static Closeable load(android.content.Context context, CommandExecution execution, Callback callback) {
        final ByteArrayOutputStream listing = new ByteArrayOutputStream();
        return execution.start(listCommand(curl(context), execution.shell(), installer(execution)), "", null,
                (bytes, offset, length) -> {
                    if (listing.size() + length > LISTING_LIMIT_BYTES) throw new IOException("The installer listing is too large");
                    listing.write(bytes, offset, length);
                },
                (result, error) -> {
                    if (error != null) { callback.loaded(null, error); return; }
                    if (result.exitCode() != 0) {
                        final String detail = result.stderr().trim();
                        callback.loaded(null, new IOException(detail.isEmpty()
                                ? "ShrootKit exited with status " + result.exitCode() : detail));
                        return;
                    }
                    try {
                        callback.loaded(parse(listing.toString(StandardCharsets.UTF_8)), null);
                    } catch (org.json.JSONException | IllegalArgumentException invalid) {
                        callback.loaded(null, new IOException("Invalid ShrootKit listing: " + invalid.getMessage(), invalid));
                    }
                });
    }

    static Catalog parse(String json) throws org.json.JSONException {
        final var root = new org.json.JSONObject(json.trim());
        if (root.getInt("format") != FORMAT) {
            throw new IllegalArgumentException("unsupported listing format " + root.getInt("format"));
        }
        final var items = root.getJSONArray("distributions");
        final var distributions = new ArrayList<Distribution>();
        for (int i = 0; i < items.length(); i++) {
            final var item = items.getJSONObject(i);
            final String id = item.getString("id");
            if (!id.matches("[a-z0-9][a-z0-9.-]{0,31}")) throw new IllegalArgumentException("invalid distribution " + id);
            final var profiles = item.getJSONArray("gui");
            final var gui = new ArrayList<String>();
            for (int j = 0; j < profiles.length(); j++) {
                final String profile = profiles.getString(j);
                // A profile this version cannot describe is not offered; the console still installs it.
                if (GUI_ORDER.contains(profile)) gui.add(profile);
            }
            gui.sort(Comparator.comparingInt(GUI_ORDER::indexOf));
            if (!gui.contains(item.getString("defaultGui"))) continue;
            distributions.add(new Distribution(id, item.getString("version"), item.optString("description", ""),
                    gui, item.getString("defaultGui"), item.getString("defaultGpu"),
                    item.getBoolean("supportsPackageOptions")));
        }
        return new Catalog(distributions);
    }

    /**
     * ShrootKit maps Android's language into the guest locale and selects CJK fonts for Chinese,
     * Japanese and Korean, whose glyphs the basic fonts lack. The wizard shows the same default.
     */
    static String defaultFonts(Locale locale) {
        if (locale == null) return "basic";
        return switch (locale.getLanguage()) {
            case "zh", "ja", "ko" -> "cjk";
            default -> "basic";
        };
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
