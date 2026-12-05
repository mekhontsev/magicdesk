package io.github.mekhontsev.magicdesk;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONException;

/** Theme-model adapter; archive admission, media decoding and storage stay in ThemeBundleStore. */
final class AppearanceBundles {
    private AppearanceBundles() {}

    static ShellAppearance read(InputStream input) throws IOException {
        return read(ThemeAssets.get(MagicDeskApplication.applicationContext()).store(), input);
    }

    static ShellAppearance read(ThemeBundleStore store, InputStream input) throws IOException {
        var bundle = store.importBundle(input, AppearanceBundles::validate);
        var appearance = parse(bundle.themeJson());
        return appearance.withResources(appearance.resources().withBundle(bundle.digest()));
    }

    private static void validate(String json, Map<String, ThemeBundle.Entry> entries) throws IOException {
        var resources = parse(json).resources();
        if (!resources.bundle().isEmpty()) throw new IOException("Portable theme.json must omit its installed bundle digest");
        validateResources(resources, entries);
    }

    private static ShellAppearance parse(String document) throws IOException {
        try { return ShellAppearanceJson.parse(document); }
        catch (JSONException | IllegalArgumentException error) { throw new IOException(error.getMessage(), error); }
    }

    private static void validateResources(ShellResources resources, Map<String, ThemeBundle.Entry> entries) throws IOException {
        for (String path : resources.iconAssets().values()) ThemeBundle.require(entries, path, ThemeBundle.Kind.ICON);
        if (!resources.font().isEmpty()) ThemeBundle.require(entries, resources.font(), ThemeBundle.Kind.FONT);
        if (!resources.wallpaper().isEmpty()) ThemeBundle.require(entries, resources.wallpaper(), ThemeBundle.Kind.WALLPAPER);
        if (resources.shader() != null) for (var texture : resources.shader().textures()) {
            texture.checkSize(ThemeBundle.require(entries, texture.path(), ThemeBundle.Kind.WALLPAPER).image());
        }
    }

    static void write(ShellAppearance appearance, OutputStream output) throws IOException {
        write(ThemeAssets.get(MagicDeskApplication.applicationContext()).store(), appearance, output);
    }

    static void write(ThemeBundleStore store, ShellAppearance appearance, OutputStream output) throws IOException {
        final String document;
        try {
            document = ShellAppearanceJson.formatDocument(
                    ShellAppearanceJson.encode(appearance.withResources(appearance.resources().withBundle(""))));
        } catch (JSONException error) { throw new IOException(error.getMessage(), error); }
        var resources = appearance.resources();
        if (resources.hasBundleAssets()) {
            store.exportBundle(resources.bundle(), document, output, (json, entries) -> validateResources(resources, entries));
            return;
        }
        var limits = store.limits();
        byte[] bytes = document.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limits.bytes(ThemeBundle.Kind.THEME)) throw new IOException("Appearance document exceeds theme byte budget");
        if (bytes.length > limits.expandedBytes() || 22 + bytes.length + 96 > limits.archiveBytes()) {
            throw new IOException("Export exceeds theme byte budget");
        }
        // An appearance without binary assets needs no installed bundle or storage allocation.
        try (var zip = new ZipOutputStream(new FilterOutputStream(output) {
            @Override public void close() throws IOException { flush(); }
        })) {
            writeEntry(zip, "theme.json", bytes);
        }
    }

    private static void writeEntry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Theme export cancelled");
        CRC32 crc = new CRC32(); crc.update(bytes);
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED); entry.setSize(bytes.length); entry.setCompressedSize(bytes.length);
        entry.setCrc(crc.getValue()); entry.setTime(315619200000L);
        zip.putNextEntry(entry); zip.write(bytes); zip.closeEntry();
    }
}
