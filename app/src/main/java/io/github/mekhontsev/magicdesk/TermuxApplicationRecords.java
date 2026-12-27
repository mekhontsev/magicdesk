package io.github.mekhontsev.magicdesk;

import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Bounded decoding and XDG desktop-file identity, independent of the command transport. */
final class TermuxApplicationRecords {
    private static final String PROOT = "/magicdesk-proot/";

    static boolean prootPath(String path) { return path.startsWith(PROOT); }

    static List<DesktopApplicationRepository.Entry> parse(String output) {
        return parse(output, null);
    }

    static List<DesktopApplicationRepository.Entry> parse(String output, LinuxLaunchRecipe.Environment proot) {
        if (output.length() > 512 * 1024 || !(output.equals("END\n") || output.endsWith("\nEND\n")))
            throw new IllegalArgumentException("Termux application catalog is incomplete or too large");
        List<DesktopApplicationRepository.Entry> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        String body = output.substring(0, output.length() - 4);
        int records = 0;
        for (String line : body.split("\n")) {
            if (line.isEmpty()) continue;
            String[] fields = line.split("\t", -1);
            if (fields.length != 2 || ++records > 256) throw new IllegalArgumentException("Invalid Termux catalog record");
            String location;
            try { location = decode(fields[0]); }
            catch (CharacterCodingException invalidFilename) { continue; }
            int separator = location.indexOf('\0');
            if (!location.startsWith("/") || separator < 1)
                throw new IllegalArgumentException("Invalid application path");
            String kind = location.substring(location.lastIndexOf('/', separator) + 1, separator);
            GraphicalProtocol session = switch (kind) {
                case "applications" -> null;
                case "xsessions" -> GraphicalProtocol.X11;
                case "wayland-sessions" -> GraphicalProtocol.WAYLAND;
                default -> throw new IllegalArgumentException("Invalid Termux catalog directory");
            };
            String relative = location.substring(separator + 1);
            if (relative.startsWith("/") || relative.startsWith("../") || !relative.endsWith(".desktop")
                    || relative.indexOf('\0') >= 0 || !java.nio.file.Path.of(relative).normalize().toString().equals(relative))
                throw new IllegalArgumentException("Invalid relative desktop entry");
            String id = kind + '/' + relative.replace('/', '-');
            if (!ids.add(id)) continue;
            String path = location.replace('\0', '/');
            String contents;
            try { contents = decode(fields[1]); }
            catch (CharacterCodingException invalidFile) { continue; }
            var entry = DesktopEntryFile.parseTermuxCatalogEntry(contents, path, session);
            if (entry == null) continue;
            if (proot != null) {
                var linux = entry.shortcut;
                try {
                    var recipe = LinuxLaunchRecipe.installed(linux, path, proot.target(), proot);
                    // Only theme names have meaning outside this guest. Never resolve its absolute paths in Termux.
                    String icon = !linux.icon.contains("/") && !linux.icon.contains(":") ? linux.icon : "";
                    var shortcut = recipe.withInstalledIcon(icon, linux.graphics == null ? "" : linux.graphics.startupClass());
                    entry = new DesktopApplicationRepository.Entry(shortcut, PROOT + proot.target() + "/" + id,
                            null, false, DesktopApplicationRepository.Entry.linuxSummary("PRoot", session));
                } catch (IllegalArgumentException invalidRecipe) { continue; }
            }
            result.add(entry);
        }
        result.sort(Comparator.comparing(entry -> entry.shortcut.name, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(result);
    }

    private static String decode(String value) throws CharacterCodingException {
        return StrictUtf8.decode(Base64.getDecoder().decode(value));
    }
    private TermuxApplicationRecords() { }
}
