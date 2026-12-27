package io.github.mekhontsev.magicdesk;

import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Bounded parser and writer for MagicDesk's Desktop Entry subset. */
final class DesktopEntryFile {
    private static final String HEADER = "[Desktop Entry]";
    private static final String EXTENSION = ".desktop";
    private static final int MAX_BYTES = 64 * 1024;

    private DesktopEntryFile() {
    }

    static DesktopEntry read(final DesktopFileInfo file) {
        if (file == null || !isCandidate(
                file.name, file.size, file.directory)) {
            return null;
        }
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                ShellAccess.openDesktopFile(file.relativePath))) {
            return resolve(parse(readUtf8(input)));
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    static DesktopEntry read(final ShellFileInfo file) {
        if (file == null || !file.isRegularFile() || !isCandidate(
                file.name, file.size, file.directory)) {
            return null;
        }
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                ShellAccess.openVerifiedShellFile(file, "r"))) {
            return resolve(parse(readUtf8(input)));
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    static DesktopFileInfo createFolder(final ShellFileInfo target)
            throws IOException {
        if (target == null || !target.directory) {
            throw new IllegalArgumentException(
                    "shortcut target must be a directory");
        }
        final Path normalized =
                ShellFilePathPolicy.absolute(target.absolutePath);
        final String displayName = "/".equals(target.name)
                ? "Filesystem" : target.name;
        return create(
                displayName,
                encodeLink(displayName, normalized.toString()));
    }

    static DesktopFileInfo createApplication(
            final DesktopApplicationShortcut shortcut) throws IOException {
        if (shortcut == null) {
            throw new IllegalArgumentException("missing application shortcut");
        }
        return create(shortcut.name, encodeApplication(shortcut));
    }

    static DesktopFileInfo createWebLink(
            final String name, final String url) throws IOException {
        return create(name, encodeWebLink(name, url));
    }

    static DesktopEntry parse(final String encoded) {
        final Map<String, String> values = parseValues(encoded);
        if (values == null) {
            return null;
        }
        final String type = values.get("Type");
        if ("Link".equals(type)) {
            return parseLink(values);
        }
        if ("Application".equals(type)) {
            return parseApplication(values);
        }
        return null;
    }

    static DesktopApplicationShortcut parseTermuxApplication(String encoded) {
        return parseTermuxApplicationValues(parseValues(encoded));
    }

    static DesktopApplicationRepository.Entry parseTermuxCatalogEntry(String encoded, String path,
            GraphicalProtocol session) {
        final Map<String, String> values = parseValues(encoded);
        if (values == null) return null;
        if (session != null) {
            // Session directories declare the protocol. They never supply file handlers or managed shortcuts.
            if ("true".equalsIgnoreCase(values.get("Terminal"))) return null;
            values.keySet().removeIf(key -> key.startsWith("X-MagicDesk-") || key.equals("MimeType"));
            values.put("X-MagicDesk-Graphics", session.wireName);
            values.put("X-MagicDesk-GraphicsMode", "desktop");
        }
        final boolean userShortcut = "true".equals(values.get("X-MagicDesk-UserShortcut"));
        final DesktopApplicationShortcut shortcut = parseTermuxApplicationValues(values);
        if (shortcut == null) return null;
        return new DesktopApplicationRepository.Entry(shortcut, path, null, userShortcut,
                DesktopApplicationRepository.Entry.linuxSummary("Termux", session));
    }

    private static DesktopApplicationShortcut parseTermuxApplicationValues(Map<String, String> values) {
        return parseLinuxApplicationValues(values, "termux");
    }

    static DesktopApplicationShortcut parseGuestApplication(String encoded) {
        return parseLinuxApplicationValues(parseValues(encoded), "shell");
    }

    private static DesktopApplicationShortcut parseLinuxApplicationValues(Map<String, String> values, String backend) {
        if (values == null || !"Application".equals(values.get("Type"))
                || "true".equalsIgnoreCase(values.get("Hidden"))
                || "true".equalsIgnoreCase(values.get("NoDisplay"))) return null;
        // Installed Linux entries are commands, never Android launch descriptors.
        boolean managedTerminal = backend.equals("termux") && "true".equals(values.get("X-MagicDesk-UserShortcut"))
                && "true".equalsIgnoreCase(values.get("Terminal"));
        values.keySet().removeIf(key -> key.startsWith("X-MagicDesk-")
                && !(managedTerminal && key.startsWith("X-MagicDesk-Shroot"))
                && !key.equals("X-MagicDesk-Graphics") && !key.equals("X-MagicDesk-GraphicsMode")
                && !key.equals("X-MagicDesk-GraphicsConnection")
                && !key.equals("X-MagicDesk-KeyboardDirectory") && !key.equals("X-MagicDesk-FileEnvironment"));
        values.put("X-MagicDesk-ExecBackend", backend);
        values.put("X-MagicDesk-ExecSyntax", "argv");
        if (!"true".equalsIgnoreCase(values.get("Terminal"))) values.putIfAbsent("X-MagicDesk-Graphics", "x11");
        return parseApplication(values);
    }

    static String encodeLink(final String name, final String targetPath) {
        final String normalized =
                ShellFilePathPolicy.normalizeShellAbsolute(targetPath);
        final String url;
        try {
            url = new URI("file", null, normalized, null).toASCIIString();
        } catch (URISyntaxException error) {
            throw new IllegalArgumentException("invalid shortcut target", error);
        }
        return checkedEncoding(HEADER + "\n"
                + "Version=1.5\n"
                + "Type=Link\n"
                + "Name=" + escape(DesktopEntry.requireName(name)) + "\n"
                + "URL=" + url + "\n"
                + "Icon=folder\n");
    }

    static String encodeWebLink(final String name, final String url) {
        return checkedEncoding(HEADER + "\n"
                + "Version=1.5\n"
                + "Type=Link\n"
                + "Name=" + escape(DesktopEntry.requireName(name)) + "\n"
                + "URL=" + DesktopWebShortcut.normalizeUrl(url) + "\n"
                + "Icon=web-browser\n");
    }

    static String encodeApplication(
            final DesktopApplicationShortcut shortcut) {
        final StringBuilder encoded = new StringBuilder()
                .append(HEADER).append('\n')
                .append("Version=1.5\n")
                .append("Type=Application\n")
                .append("Name=").append(escape(shortcut.name)).append('\n');
        append(encoded, "Icon", shortcut.icon);
        append(encoded, "Exec", shortcut.exec);
        if (shortcut.guest != null) {
            var guest = shortcut.guest;
            append(encoded, "X-MagicDesk-ShrootBinding", guest.binding(shortcut.exec));
            append(encoded, "X-MagicDesk-ShrootStore", guest.store());
            append(encoded, "X-MagicDesk-ShrootCommand", guest.command());
            append(encoded, "X-MagicDesk-ShrootDirectory", guest.directory());
            append(encoded, "X-MagicDesk-ShrootUser", guest.user());
            if (guest.magicDesk()) append(encoded, "X-MagicDesk-ShrootBridge", "true");
        }
        append(encoded, "Path", shortcut.workingDirectory);
        append(encoded, "MimeType", shortcut.mimeTypes.encode());
        if (shortcut.application != null) {
            append(encoded, "X-MagicDesk-AppIdentity",
                    shortcut.application.persistentKey());
        }
        if (shortcut.terminal) {
            append(encoded, "Terminal", "true");
        }
        if (shortcut.launchTarget != null) {
            append(encoded, "X-MagicDesk-Package",
                    shortcut.launchTarget.packageName);
            append(encoded, "X-MagicDesk-Activity",
                    shortcut.launchTarget.activityClassName);
            append(encoded, "X-MagicDesk-Action",
                    shortcut.launchTarget.action);
        }
        append(encoded, "X-MagicDesk-Intent", shortcut.intentUri);
        append(encoded, "X-MagicDesk-AppShortcut",
                shortcut.appShortcutId);
        append(encoded, "X-MagicDesk-WindowMode",
                shortcut.launchMode.wireName);
        if (shortcut.execBackend != DesktopExecBackend.SHELL) {
            append(encoded, "X-MagicDesk-ExecBackend",
                    shortcut.execBackend.wireName);
        }
        if (shortcut.defaultLaunch) {
            append(encoded, "X-MagicDesk-Default", "true");
        }
        if (shortcut.literalExec) append(encoded, "X-MagicDesk-ExecSyntax", "argv");
        if (shortcut.graphics != null) {
            append(encoded, "X-MagicDesk-Graphics", shortcut.graphics.protocol().wireName);
            append(encoded, "StartupWMClass", shortcut.graphics.startupClass());
            append(encoded, "X-MagicDesk-GraphicsMode", shortcut.graphics.desktop() ? "desktop" : "application");
            append(encoded, "X-MagicDesk-KeyboardDirectory", shortcut.graphics.keyboardDirectory());
            append(encoded, "X-MagicDesk-FileEnvironment", shortcut.graphics.fileEnvironment());
            if (shortcut.graphics.connectionMode() != GraphicalConnectionMode.AUTO)
                append(encoded, "X-MagicDesk-GraphicsConnection", shortcut.graphics.connectionMode().wireName);
        }
        return checkedEncoding(encoded.toString());
    }

    static String encodeRecent(final RecentApplicationStore.Entry entry) {
        final StringBuilder encoded = new StringBuilder(encodeApplication(entry.shortcut()));
        append(encoded, "X-MagicDesk-LastUsed", Long.toString(entry.lastUsed()));
        append(encoded, "X-MagicDesk-Source", entry.sourcePath());
        append(encoded, "X-MagicDesk-TermuxPackage", entry.termuxPackage());
        return checkedEncoding(encoded.toString());
    }

    static RecentApplicationStore.Entry parseRecent(final String encoded) {
        final Map<String, String> values = parseValues(encoded);
        if (values == null || !"Application".equals(values.get("Type"))) return null;
        try {
            return new RecentApplicationStore.Entry(parseApplication(values),
                    value(values, "X-MagicDesk-Source"), value(values, "X-MagicDesk-TermuxPackage"),
                    Long.parseLong(value(values, "X-MagicDesk-LastUsed")));
        } catch (IllegalArgumentException error) { return null; }
    }

    static String applicationExec(final String intentUri) {
        if (intentUri == null || intentUri.isEmpty()) {
            return "";
        }
        return "/system/bin/am start --user current \""
                + intentUri.replace("\\", "\\\\")
                        .replace("\"", "\\\"")
                        .replace("`", "\\`")
                        .replace("$", "\\$")
                        .replace("%", "%%")
                + "\"";
    }

    static String shortcutFileName(final String displayName) {
        String stem = DesktopEntry.requireName(displayName)
                .replace('/', '_')
                .replace('\\', '_');
        if (".".equals(stem) || "..".equals(stem)) {
            stem = "Shortcut";
        }
        stem = DesktopPathPolicy.validateName(stem);
        return stem.toLowerCase(Locale.ROOT).endsWith(EXTENSION)
                ? stem : stem + EXTENSION;
    }

    private static DesktopFileInfo create(
            final String displayName,
            final String encoded) throws IOException {
        ContentStreamCopy.checkCancelled(null);
        final byte[] bytes = encodeUtf8(encoded);
        try (ShellFileCreation creation = ShellAccess.beginShellFileCreation(
                ProfileSharedStorage.app().desktop, shortcutFileName(displayName))) {
            try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(
                    creation.open())) {
                output.write(bytes);
            }
            ContentStreamCopy.checkCancelled(null);
            creation.commit();
            return ShellAccess.getDesktopFileInfo(creation.file.name);
        }
    }

    private static Map<String, String> parseValues(final String encoded) {
        try {
            encodeUtf8(encoded);
        } catch (IllegalArgumentException error) {
            return null;
        }
        final Map<String, String> values = new LinkedHashMap<>();
        boolean inDesktopEntry = false;
        for (final String line : encoded.split("\\r?\\n", -1)) {
            final String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                inDesktopEntry = HEADER.equals(trimmed);
                continue;
            }
            if (!inDesktopEntry) {
                continue;
            }
            final int separator = line.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            final String key = line.substring(0, separator).trim();
            if (!values.containsKey(key)) {
                values.put(key, unescape(line.substring(separator + 1)));
            }
        }
        return values;
    }

    private static DesktopEntry parseLink(
            final Map<String, String> values) {
        final String name = values.get("Name");
        final String rawUrl = values.get("URL");
        if (rawUrl == null) {
            return null;
        }
        final URI uri;
        try {
            uri = new URI(rawUrl);
        } catch (URISyntaxException | RuntimeException error) {
            return null;
        }
        if ("file".equalsIgnoreCase(uri.getScheme())) {
            if (uri.getRawAuthority() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                return null;
            }
            try {
                return new DesktopFolderShortcut(
                        name,
                        ShellFilePathPolicy.normalizeShellAbsolute(
                                uri.getPath()),
                        false);
            } catch (IllegalArgumentException error) {
                return null;
            }
        }
        try {
            return new DesktopWebShortcut(
                    name, value(values, "Icon"), rawUrl);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private static DesktopApplicationShortcut parseApplication(
            final Map<String, String> values) {
        final String name = values.get("Name");
        final String intentUri = value(values, "X-MagicDesk-Intent");
        final String appShortcutId = value(
                values, "X-MagicDesk-AppShortcut");
        final String exec = value(values, "Exec");
        if (intentUri.isEmpty()
                && appShortcutId.isEmpty()
                && exec.isEmpty() && !"true".equalsIgnoreCase(value(values, "X-MagicDesk-Default"))) {
            return null;
        }
        AppLaunchTarget target = null;
        final String packageName = value(values, "X-MagicDesk-Package");
        final String activity = value(values, "X-MagicDesk-Activity");
        final String action = value(values, "X-MagicDesk-Action");
        try {
            final String protocol = value(values, "X-MagicDesk-Graphics");
            final String graphicsMode = value(values, "X-MagicDesk-GraphicsMode");
            if (!graphicsMode.isEmpty() && !graphicsMode.equals("application") && !graphicsMode.equals("desktop")) return null;
            if (protocol.isEmpty() && (!graphicsMode.isEmpty() || !value(values, "X-MagicDesk-KeyboardDirectory").isEmpty()
                    || !value(values, "X-MagicDesk-FileEnvironment").isEmpty()
                    || !value(values, "X-MagicDesk-GraphicsConnection").isEmpty())) return null;
            final String syntax = value(values, "X-MagicDesk-ExecSyntax");
            if (!syntax.isEmpty() && !syntax.equals("argv")) return null;
            if (!packageName.isEmpty()) {
                target = activity.isEmpty()
                        ? AppLaunchTarget.packageDefault(packageName)
                        : AppLaunchTarget.explicit(
                                packageName, activity, action);
            }
            var shortcut = new DesktopApplicationShortcut(
                    name,
                    value(values, "Icon"),
                    exec,
                    target,
                    intentUri,
                    DesktopLaunchMode.parse(
                            values.get("X-MagicDesk-WindowMode")),
                    "true".equalsIgnoreCase(
                            value(values, "X-MagicDesk-Default")),
                    DesktopExecBackend.parse(
                            values.getOrDefault("X-MagicDesk-ExecBackend", DesktopExecBackend.SHELL.wireName)),
                    "true".equalsIgnoreCase(
                            value(values, "Terminal")),
                    value(values, "Path"),
                    DesktopMimeTypes.parse(value(values, "MimeType")),
                    appShortcutId).withApplication(
                            values.containsKey("X-MagicDesk-AppIdentity")
                                    ? AppIdentity.fromPersistentKey(value(
                                            values, "X-MagicDesk-AppIdentity"))
                                    : null).withGraphics(protocol.isEmpty() ? null : new GraphicalLaunchOptions(
                                            GraphicalProtocol.parse(protocol), graphicsMode.equals("desktop"), value(values, "X-MagicDesk-KeyboardDirectory"),
                                            value(values, "StartupWMClass"), value(values, "X-MagicDesk-FileEnvironment"),
                                            GraphicalConnectionMode.parse(value(values, "X-MagicDesk-GraphicsConnection"))))
                                    .withLiteralExec(!protocol.isEmpty() || syntax.equals("argv"));
            if (!values.containsKey("X-MagicDesk-ShrootStore")) return shortcut;
            var guest = new GuestShortcut(value(values, "X-MagicDesk-ShrootStore"),
                    value(values, "X-MagicDesk-ShrootCommand"), value(values, "X-MagicDesk-ShrootDirectory"),
                    value(values, "X-MagicDesk-ShrootUser"), "true".equals(value(values, "X-MagicDesk-ShrootBridge")), null);
            return guest.binding(exec).equals(value(values, "X-MagicDesk-ShrootBinding")) ? shortcut.withGuest(guest) : shortcut;
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private static DesktopEntry resolve(final DesktopEntry entry) {
        if (!(entry instanceof DesktopFolderShortcut)) {
            return entry;
        }
        final DesktopFolderShortcut shortcut =
                (DesktopFolderShortcut) entry;
        boolean available = false;
        try {
            available = ShellAccess.getShellFileInfo(
                    shortcut.targetPath).directory;
        } catch (IOException | RuntimeException ignored) {
            // Broken links remain visible so they can be inspected or deleted.
        }
        return new DesktopFolderShortcut(
                shortcut.name, shortcut.targetPath, available);
    }

    private static boolean isCandidate(
            final String name,
            final long size,
            final boolean directory) {
        return !directory
                && size >= 0L
                && size <= MAX_BYTES
                && name != null
                && name.toLowerCase(Locale.ROOT).endsWith(EXTENSION);
    }

    static String readUtf8(final InputStream input) throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        ContentStreamCopy.copy(input, output, null, MAX_BYTES);
        return StrictUtf8.decode(output.toByteArray());
    }

    private static String checkedEncoding(final String encoded) {
        encodeUtf8(encoded);
        return encoded;
    }

    private static byte[] encodeUtf8(final String encoded) {
        if (encoded == null) {
            throw new IllegalArgumentException("missing desktop entry");
        }
        // Bound the allocation first, then check the actual persisted representation.
        if (encoded.length() > MAX_BYTES) {
            throw new IllegalArgumentException("desktop entry is too large");
        }
        final byte[] bytes = StrictUtf8.encode(encoded);
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("desktop entry is too large");
        }
        return bytes;
    }

    private static void append(
            final StringBuilder encoded,
            final String key,
            final String value) {
        if (value != null && !value.isEmpty()) {
            encoded.append(key).append('=').append(escape(value)).append('\n');
        }
    }

    private static String value(
            final Map<String, String> values,
            final String key) {
        final String value = values.get(key);
        return value == null ? "" : value;
    }

    private static String escape(final String value) {
        return value.replace("\\", "\\\\")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static String unescape(final String value) {
        final StringBuilder result = new StringBuilder(value.length());
        boolean escaped = false;
        for (int index = 0; index < value.length(); index++) {
            final char character = value.charAt(index);
            if (!escaped && character == '\\') {
                escaped = true;
                continue;
            }
            if (!escaped) {
                result.append(character);
                continue;
            }
            switch (character) {
                case 'n':
                    result.append('\n');
                    break;
                case 'r':
                    result.append('\r');
                    break;
                case 't':
                    result.append('\t');
                    break;
                case 's':
                    result.append(' ');
                    break;
                default:
                    result.append(character);
                    break;
            }
            escaped = false;
        }
        if (escaped) {
            result.append('\\');
        }
        return result.toString();
    }
}
