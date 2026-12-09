package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class GuestEnvironmentLibraryTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final class Images implements GuestEnvironmentLibrary.Images {
        final List<List<String>> commands = new ArrayList<>();
        final Map<String, JSONObject> records = new LinkedHashMap<>();
        final Map<Path, String> applications = new HashMap<>();
        final Map<String, String> icons = new HashMap<>();
        GuestEnvironmentLibrary.Environment add(Path root, String name) throws Exception {
            String id = UUID.randomUUID().toString();
            Path store = root.resolve("instances").resolve(UUID.randomUUID().toString());
            records.put(name, new JSONObject().put("name", name).put("id", id).put("image", "")
                    .put("source", "fixture").put("store", store.toString()));
            return new GuestEnvironmentLibrary.Environment(name, id, "", "fixture", store);
        }
        Exception failure;
        @Override public String invoke(String... args) throws Exception {
            commands.add(List.of(args));
            if (failure != null) throw failure;
            if (args[0].equals("--library")) {
                String operation = args[2];
                if (operation.equals("list")) return new JSONArray(records.values()).toString();
                if (operation.equals("resolve")) return records.get(args[3]).toString();
                if (operation.equals("resolver")) return "";
                throw new AssertionError(operation);
            }
            Path path = Path.of(args[1]);
            if (args[0].equals("applications")) {
                String value = applications.getOrDefault(path, "");
                if (value.equals("unavailable")) throw new IOException("Unreadable environment");
                return value;
            }
            if (args[0].equals("application-roots")) return "2f7573722f7368617265\n";
            if (args[0].equals("files")) {
                var output=new StringBuilder();
                for (int i=4;i<args.length;) {
                    String hit="-"; int index=0;
                    for (;i<args.length && !args[i].equals("--next");i++,index++) {
                        String candidate=args[i];
                        if (candidate.endsWith("/broken.png")) throw new IOException("Unreadable artwork");
                        if (!hit.equals("-") || !candidate.endsWith(".png")) continue;
                        String name=Path.of(candidate).getFileName().toString().replace(".png","");
                        String value=icons.get(path+":"+name);
                        if (value!=null) hit=index+":89504e470d0a1a0a"+value;
                    }
                    output.append(hit).append('\n'); i++;
                }
                return output.toString();
            }
            if (args[0].equals("stop") || args[0].equals("launches")) return "";
            if (args[0].equals("inspect")) return "{\"kind\":\"instance\"}";
            throw new AssertionError(args[0]);
        }
    }

    private GuestEnvironmentLibrary library(Path root, Images images) {
        return new GuestEnvironmentLibrary(root, true, images, message -> { });
    }

    private static JSONArray applications(GuestEnvironmentLibrary library) throws Exception {
        var output = new ByteArrayOutputStream();
        library.writeApplications(output);
        return new JSONArray(output.toString(StandardCharsets.UTF_8));
    }

    @Test public void unusedExecutorHasNoCatalogSideEffects() throws Exception {
        Path root = temporary.getRoot().toPath().resolve("unused");
        Images images = new Images();
        var library = library(root, images);
        assertTrue(library.list().isEmpty());
        assertFalse(Files.exists(root));
        assertTrue(images.commands.isEmpty());
        images.failure = new IOException("missing explicit library: " + root);
        var selected = new GuestEnvironmentLibrary(root, false, images, message -> { });
        assertSame(images.failure, assertThrows(IOException.class, selected::list));
    }

    @Test public void nativeErrorsAndLaunchIdentityAreRetained() throws Exception {
        Path root = temporary.newFolder().toPath();
        Images images = new Images();
        var library = library(root, images);
        var environment = images.add(root, "work");
        library.stop("work", "a".repeat(32));
        assertEquals(List.of("stop", environment.store().toString(), "a".repeat(32)),
                images.commands.get(images.commands.size() - 1));
        assertEquals(environment.store().toString(), library.inspect("work").getString("store"));
        images.failure = new IOException("native library busy");
        assertSame(images.failure, assertThrows(IOException.class, () -> library.resolver("work", "nameserver ::1", true)));
        assertSame(images.failure, assertThrows(IOException.class, library::list));
        for (String name : List.of("", "../oops", "-option", "a/b", "a\n", ".", ".."))
            assertThrows(IllegalArgumentException.class, () -> library.resolve(name));
    }

    private static String desktop(String path, String icon, boolean hidden) throws Exception {
        return new JSONObject().put("path", path).put("text", "[Desktop Entry]\nType=Application\nName=Test\nExec=test\nIcon="
                + icon + "\nHidden=" + hidden + "\n").toString() + "\n";
    }

    @Test public void metadataDoesNotFetchArtworkAndIconsResolveOnlyRequestedImmutableOwners() throws Exception {
        Path root = temporary.newFolder().toPath();
        Images images = new Images(); var library = library(root, images);
        var a = images.add(root, "first"); var b = images.add(root, "second");
        images.applications.put(a.store(), desktop("/usr/share/applications/editor.desktop", "editor", false));
        images.applications.put(b.store(), desktop("/usr/share/applications/editor.desktop", "editor", false));
        images.icons.put(a.store() + ":editor", "aa"); images.icons.put(b.store() + ":editor", "bb");
        assertEquals(2, applications(library).length());
        assertFalse(images.commands.stream().anyMatch(c -> c.get(0).equals("files")));
        images.commands.clear();
        String key = "guest:" + a.id() + ":editor.desktop";
        assertEquals("89504e470d0a1a0aaa", library.icons(List.of(key)).getJSONObject(0).getString("artwork"));
        assertFalse(images.commands.stream().anyMatch(c -> c.contains(b.store().toString())));
        images.records.remove("first"); images.add(root, "first");
        assertFalse(library.icons(List.of(key)).getJSONObject(0).has("artwork"));
        assertThrows(IllegalArgumentException.class, () -> library.icons(List.of("guest:../bad:file.desktop")));
        assertThrows(IllegalArgumentException.class, () -> library.icons(java.util.Collections.nCopies(5, key)));
    }

    @Test public void hiddenEntriesMaskLowerArtworkAndOneFailureDoesNotDiscardOtherIcons() throws Exception {
        Path root = temporary.newFolder().toPath();
        Images images = new Images(); var library = library(root, images);
        var a = images.add(root, "first");
        images.applications.put(a.store(), desktop("/root/.local/share/applications/hidden.desktop", "editor", true)
                + desktop("/usr/share/applications/hidden.desktop", "editor", false)
                + desktop("/usr/share/applications/bad.desktop", "broken", false)
                + desktop("/usr/share/applications/good.desktop", "editor", false)
                + desktop("/usr/share/applications/also.desktop", "editor", false));
        images.icons.put(a.store() + ":editor", "aabb");
        images.commands.clear();
        String prefix = "guest:" + a.id() + ":";
        var result = library.icons(List.of(prefix + "hidden.desktop", prefix + "bad.desktop", prefix + "good.desktop", prefix + "also.desktop"));
        assertFalse(result.getJSONObject(0).has("artwork"));
        assertTrue(result.getJSONObject(1).has("error"));
        assertEquals("89504e470d0a1a0aaabb", result.getJSONObject(2).getString("artwork"));
        assertEquals("89504e470d0a1a0aaabb", result.getJSONObject(3).getString("artwork"));
        assertEquals(1, images.commands.stream().filter(c -> c.get(0).equals("applications")).count());
        assertEquals(1, images.commands.stream().filter(c -> c.get(0).equals("files") && c.stream().anyMatch(p->p.endsWith("/editor.png")) && c.stream().noneMatch(p->p.endsWith("/broken.png"))).count());
    }

    @Test public void unavailableEnvironmentDoesNotHideHealthyApplicationsOrArtwork() throws Exception {
        Path root = temporary.newFolder().toPath();
        Images images = new Images(); var library = library(root, images);
        var bad = images.add(root, "bad"); var good = images.add(root, "good");
        images.applications.put(bad.store(), "unavailable");
        images.applications.put(good.store(), desktop("/usr/share/applications/editor.desktop", "editor", false));
        images.icons.put(good.store() + ":editor", "abcd");
        var records = applications(library);
        assertEquals(2, records.length());
        var byOwner = new HashMap<String, JSONObject>();
        for (int i = 0; i < records.length(); ++i) {
            var record = records.getJSONObject(i);
            byOwner.put(record.getJSONObject("environment").getString("id"), record);
        }
        assertTrue(byOwner.get(bad.id()).getString("error").contains("Unreadable environment"));
        var healthy = byOwner.get(good.id());
        assertFalse(healthy.has("error"));
        assertEquals(good.store().toString(), healthy.getJSONObject("environment").getString("store"));
        assertEquals("/usr/share/applications/editor.desktop", healthy.getString("path"));
        assertTrue(healthy.getString("text").contains("Icon=editor"));
        var icons = library.icons(List.of("guest:" + bad.id() + ":editor.desktop", "guest:" + good.id() + ":editor.desktop"));
        assertTrue(icons.getJSONObject(0).has("error"));
        assertEquals("89504e470d0a1a0aabcd", icons.getJSONObject(1).getString("artwork"));
    }

    @Test public void interruptionStopsMetadataAndArtworkAtTheInterruptedCommand() throws Exception {
        Path root = temporary.newFolder().toPath();
        Images images = new Images();
        var first = images.add(root, "first");
        var second = images.add(root, "second");
        images.applications.put(first.store(), desktop("/usr/share/applications/editor.desktop", "editor", false));
        var keys = List.of("guest:" + first.id() + ":editor.desktop", "guest:" + second.id() + ":editor.desktop");
        for (String stage : List.of("catalog", "icon-records", "icon-pixels")) {
            var interruption = new InterruptedException(stage);
            var calls = new ArrayList<String>();
            var source = new GuestEnvironmentLibrary(root, true, args -> {
                calls.add(args[0]);
                if (args[0].equals(stage.equals("icon-pixels") ? "files" : "applications")) throw interruption;
                return images.invoke(args);
            }, ignored -> { });
            var output = new ByteArrayOutputStream();
            assertSame(interruption, assertThrows(InterruptedException.class, () -> {
                if (stage.equals("catalog")) source.writeApplications(output);
                else source.icons(keys);
            }));
            assertEquals(0, output.size());
            assertEquals(stage.equals("icon-pixels") ? List.of("--library", "applications", "application-roots", "files")
                    : List.of("--library", "applications"), calls);
        }
    }

    @Test public void combinedCatalogIsBoundedInWireBytesBeforePublishingOrReadingMoreStores() throws Exception {
        Path root = temporary.newFolder().toPath();
        Images images = new Images();
        var catalog = library(root, images);
        String entry = new JSONObject().put("text", "\u754c".repeat(GuestCommandReply.JSON_LIMIT / 6)).toString();
        int wireBytes = entry.getBytes(StandardCharsets.UTF_8).length;
        assertTrue(wireBytes > GuestCommandReply.JSON_LIMIT / 2 && wireBytes < GuestCommandReply.JSON_LIMIT);
        for (String name : List.of("first", "second", "unneeded"))
            images.applications.put(images.add(root, name).store(), entry);
        images.commands.clear();
        var output = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> catalog.writeApplications(output));
        assertEquals(0, output.size());
        assertEquals(2, images.commands.stream().filter(c -> c.get(0).equals("applications")).count());
    }
}
