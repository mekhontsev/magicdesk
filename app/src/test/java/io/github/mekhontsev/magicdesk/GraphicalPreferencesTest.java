package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.nio.file.Files;
import java.nio.file.Path;

public final class GraphicalPreferencesTest {
    @Test public void settingIsAppPrivateAndCapturedValuesDoNotChange() throws Exception {
        String renderer = Files.readString(Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedRenderer.java"))
                .replace("package io.github.mekhontsev.magicdesk.hosted;", "");
        RuntimeSourceFixture.verify(renderer + "static "
                + RuntimeSourceFixture.nestedClass("GraphicalPreferences", "GraphicalPreferences")
                + "static " + RuntimeSourceFixture.nestedClass("VideoDecoding", "VideoDecoding") + """
            static class R { static class string {
                static final int graphics_renderer_software = 1, graphics_renderer_automatic = 2;
            } }
            static class Context {
                static final int MODE_PRIVATE = 0;
                final Preferences preferences = new Preferences();
                Preferences getSharedPreferences(String name, int mode) {
                    check(name.equals("graphics") && mode == MODE_PRIVATE, "not app-private graphics settings");
                    return preferences;
                }
            }
            static class Preferences {
                final java.util.Map<String, String> values = new java.util.HashMap<>();
                String getString(String key, String fallback) { return values.getOrDefault(key, fallback); }
                boolean getBoolean(String key, boolean fallback) {
                    return Boolean.parseBoolean(getString(key, Boolean.toString(fallback)));
                }
                Preferences putBoolean(String key, boolean value) { return putString(key, Boolean.toString(value)); }
                Preferences edit() { return this; }
                Preferences putString(String key, String value) { values.put(key, value); return this; }
                void apply() { }
            }
            public static void verify() {
                var context = new Context();
                var first = GraphicalPreferences.renderer(context);
                check(first == HostedRenderer.AUTOMATIC && !first.softwareOnly(), "default renderer");
                check(!GraphicalPreferences.venus(context), "guest driver changed by default");
                check(!GraphicalPreferences.androidMenu(context), "app list exposed by default");
                check(VideoDecoding.enabled(context), "hardware decoding should be automatic");
                VideoDecoding.setEnabled(context, false);
                check(VideoDecoding.enabled(new Context()), "other package changed");
                GraphicalPreferences.setAndroidMenu(context, true);
                GraphicalPreferences.setVenus(context,true);
                check(GraphicalPreferences.venus(context) && first==GraphicalPreferences.renderer(context), "guest choice changed compositor");
                GraphicalPreferences.setRenderer(context, HostedRenderer.SOFTWARE);
                var second = GraphicalPreferences.renderer(context);
                check(second.softwareOnly() && !first.softwareOnly(), "existing capture changed");
                check(GraphicalPreferences.venus(context), "compositor changed guest choice");
                check(GraphicalPreferences.androidMenu(context), "graphics changes reset menu consent");
                check(!VideoDecoding.enabled(context), "renderer changed decoder preference");
                VideoDecoding.setEnabled(context, true);
                check(GraphicalPreferences.venus(context) && GraphicalPreferences.renderer(context) == second,
                        "video changed graphics");
                check(context.preferences.values.get("renderer").equals("software"), "stable persisted id");
                GraphicalPreferences.setRenderer(context, HostedRenderer.AUTOMATIC);
                check(second.softwareOnly() && !GraphicalPreferences.renderer(context).softwareOnly(), "reset capture");
                check(HostedRenderer.fromId(second.id) == second, "server transport round trip");
                try { HostedRenderer.fromId("invalid"); throw new AssertionError("silent fallback"); }
                catch (IllegalArgumentException expected) { }
            }
            """);
    }
}
