package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import org.json.JSONObject;
import java.util.List;
import static org.junit.Assert.*;

public final class ShellCompositionTest {
    @Test public void allDocumentedExamplesUseTheProductionValidator() throws Exception {
        var directory = java.nio.file.Path.of("../docs/themes");
        try (var files = java.nio.file.Files.list(directory)) {
            for (var file : files.filter(path -> path.toString().endsWith(".json")).toList()) {
                var theme = ShellAppearanceJson.parse(java.nio.file.Files.readString(file));
                assertEquals(theme, ShellAppearanceJson.parse(ShellAppearanceJson.encode(theme).toString()));
            }
        }
    }
    @Test public void resolvedDocumentsValidateAgainstThePublishedSchema() throws Exception {
        for (String preset : new String[] {"dark", "light", "contrast"}) {
            var original = ShellAppearance.preset(preset);
            var json = ShellAppearanceJson.encode(original);
            ShellAppearanceSchema.validate(json);
            assertEquals(original, ShellAppearanceJson.parse(json.toString()));
        }
        JSONObject schema = ShellAppearanceSchema.document();
        schema.getJSONObject("properties").remove("colors");
        assertTrue(ShellAppearanceSchema.document().getJSONObject("properties").has("colors"));
    }
    @Test public void componentsAndMotionRoundTrip() throws Exception {
        var theme = ShellAppearanceJson.parse("""
                {"version":7,"composition":{"panels":[{"id":"dock","components":[
                  {"type":"clock","clock":"date_time","widthDp":180},
                  {"type":"spacer"},{"type":"start","label":"Launch"},
                  {"type":"tasks"},{"type":"spacer"},
                  {"type":"status","minViewportDp":600,"indicators":["volume","network"]}]}],
                  "start":{"sections":["android","recent"],"presentation":"list","tileWidthDp":120,"iconSizeDp":32}},
                  "motion":{"panels":"fade","taskbar":"fade","feedbackMs":80,"curve":"smooth"},
                  "feedback":{"hover":"accent"},"resources":{"icons":{"desktop":"windows"}}}
                """);
        assertEquals(theme, ShellAppearanceJson.parse(ShellAppearanceJson.encode(theme).toString()));
        assertEquals(ShellResources.Icon.WINDOWS, theme.resources().resolve(ShellResources.Icon.DESKTOP));
        assertEquals(UiColor.ACCENT, theme.feedback().hover());
        assertEquals(theme.composition(), theme.withStyle(ShellAppearance.preset("light")).composition());
        assertEquals(theme.resources(), theme.withStyle(ShellAppearance.preset("light")).resources());
        assertThrows(UnsupportedOperationException.class, () -> theme.composition().panels().clear());
    }
    @Test public void errorsIdentifyTheExactBoundary() throws Exception {
        invalid("{\"composition\":{\"panels\":[{\"id\":\"main\",\"components\":[{\"type\":\"exec\"}]} ]}}", "/composition/panels/0/components/0/type");
        invalid("{\"composition\":{\"panels\":[{\"id\":\"main\",\"components\":[{\"type\":\"clock\",\"label\":\"x\"}]} ]}}", "/composition/panels/0/components/0/label");
        invalid("{\"composition\":{\"panels\":[{\"id\":\"main\",\"components\":[{\"type\":\"start\",\"clock\":\"time\"}]} ]}}", "/composition/panels/0/components/0/clock");
        invalid("{\"composition\":{\"panels\":[{\"id\":\"main\",\"components\":[{\"type\":\"clock\"},{\"type\":\"clock\"}]} ]}}", "/composition/panels/0/components/1/type");
        invalid("{\"composition\":{\"panels\":[{\"id\":\"main\",\"components\":[{\"type\":\"clock\",\"widthDp\":1}]} ]}}", "/composition/panels/0/components/0/widthDp");
        invalid("{\"composition\":{\"start\":{\"sections\":[\"recent\"]}}}", "/composition/start/sections");
        invalid("{\"composition\":{\"start\":{\"sections\":[\"android\",\"android\"]}}}", "/composition/start/sections/1");
        invalid("{\"motion\":{\"durationMs\":500}}", "/motion/durationMs");
        invalid("{\"motion\":{\"panels\":\"script\"}}", "/motion/panels");
        invalid("{\"resources\":{\"icons\":{\"desktop\":\"/sdcard/icon.svg\"}}}", "/resources/icons/desktop");
        invalid("{\"shape\":{\"wrong\":1}}", "/shape/wrong");
        invalid("{\"shape\":{\"borderDp\":null}}", "/shape/borderDp");
    }
    @Test public void conditionsAndSpaceAllocationHaveNoRuntimeSideEffects() {
        var phone = ShellComposition.Component.of(ShellComposition.Kind.PHONE_SCREEN);
        assertFalse(phone.visible(false, false, 1200));
        assertFalse(phone.visible(true, true, 1200));
        assertTrue(phone.visible(false, true, 1200));
        var group = ShellComposition.Group.START;
        var slots = List.of(new ShellComponentLayout.Slot(48, 48, false, group), new ShellComponentLayout.Slot(48, 48, true, group),
                new ShellComponentLayout.Slot(0, 0, true, group), new ShellComponentLayout.Slot(72, 72, false, group));
        assertArrayEquals(new int[] {48, 114, 66, 72}, ShellComponentLayout.resolve(slots, 300).lengths());
        assertArrayEquals(new int[] {48, 48, 0, 72}, ShellComponentLayout.resolve(slots, 100).lengths());
        assertEquals(0, ShellComponentLayout.resolve(List.of(), 100).lengths().length);
    }
    @Test public void presentationVariantsRoundTripAndRejectOtherComponents() throws Exception {
        var theme = ShellAppearanceJson.parse("""
            {"composition":{"panels":[{"id":"dock","components":[
                {"type":"start","group":"start"},{"type":"tasks","group":"center","indicator":"dot"},
                {"type":"status","group":"end","battery":"both"}]}],
                "start":{"navigation":"scroll","gapDp":6}}}
            """);
        assertEquals(theme, ShellAppearanceJson.parse(ShellAppearanceJson.encode(theme).toString()));
        assertEquals(ShellComposition.Group.CENTER, theme.composition().panels().get(0).components().get(1).group());
        invalid("{\"composition\":{\"panels\":[{\"id\":\"main\",\"components\":[{\"type\":\"start\",\"battery\":\"icon\"}]}]}}", "/composition/panels/0/components/0/battery");
        invalid("{\"composition\":{\"start\":{\"gapDp\":25}}}", "/composition/start/gapDp");
        invalid("{\"composition\":{\"panels\":[{\"id\":\"main\",\"components\":[{\"type\":\"clock\",\"indicators\":[\"volume\"]}]}]}}",
                "/composition/panels/0/components/0/indicators");
        invalid("{\"composition\":{\"panels\":[{\"id\":\"main\",\"components\":[{\"type\":\"status\",\"indicators\":[\"volume\",\"volume\"]}]}]}}",
                "/composition/panels/0/components/0/indicators/1");
        invalid("{\"composition\":{\"panels\":[{\"id\":\"main\",\"components\":[{\"type\":\"status\",\"indicators\":[]}]}]}}",
                "/composition/panels/0/components/0/indicators");
    }
    @Test public void statusIndicatorsDefaultToAllAndKeepTheirOrder() throws Exception {
        var theme = ShellAppearanceJson.parse("""
            {"composition":{"panels":[{"id":"dock","components":[
                {"type":"status"},{"type":"tasks"}]},{"id":"top","edge":"top","components":[{"type":"clock"}]}]}}
            """);
        assertEquals(List.of(ShellComposition.StatusItem.values()), theme.composition().panels().get(0).components().get(0).status());
        var ordered = ShellAppearanceJson.parse("""
            {"composition":{"panels":[{"id":"dock","components":[{"type":"status","indicators":["battery","network"]}]}]}}
            """);
        assertEquals(List.of(ShellComposition.StatusItem.BATTERY, ShellComposition.StatusItem.NETWORK),
                ordered.composition().panels().get(0).components().get(0).status());
        assertEquals(ordered, ShellAppearanceJson.parse(ShellAppearanceJson.encode(ordered).toString()));
        assertThrows(IllegalArgumentException.class, () -> ShellComposition.Component.of(ShellComposition.Kind.CLOCK)
                .withStatus(List.of(ShellComposition.StatusItem.VOLUME)));
    }
    @Test public void groupsAreCenteredAndNeverOverlapOnNarrowPanels() {
        var start = ShellComposition.Group.START; var center = ShellComposition.Group.CENTER; var end = ShellComposition.Group.END;
        var slots = List.of(new ShellComponentLayout.Slot(80, 80, false, end), new ShellComponentLayout.Slot(48, 144, true, center),
                new ShellComponentLayout.Slot(120, 120, false, start));
        var wide = ShellComponentLayout.resolve(slots, 600);
        assertArrayEquals(new int[] {520, 228, 0}, wide.offsets());
        assertArrayEquals(new int[] {80, 144, 120}, wide.lengths());
        for (int available = 0; available <= 600; available++) {
            var layout = ShellComponentLayout.resolve(slots, available);
            assertTrue(layout.offsets()[2] + layout.lengths()[2] <= layout.offsets()[1]);
            assertTrue(layout.offsets()[1] + layout.lengths()[1] <= layout.offsets()[0]);
            assertEquals(layout.extent(), layout.offsets()[0] + layout.lengths()[0]);
        }
    }
    @Test public void standaloneAnchoredGroupsRetainNaturalSize() {
        for (var group : List.of(ShellComposition.Group.CENTER, ShellComposition.Group.END)) {
            var layout = ShellComponentLayout.resolve(List.of(new ShellComponentLayout.Slot(48, 144, true, group)), 600);
            assertArrayEquals(new int[] {144}, layout.lengths());
            assertEquals(group == ShellComposition.Group.CENTER ? 228 : 456, layout.offsets()[0]);
        }
    }
    @Test public void cappedFlexibleSlotsDoNotStarveOtherContents() {
        var slots = List.of(new ShellComponentLayout.Slot(48, 400, true, ShellComposition.Group.CENTER),
                new ShellComponentLayout.Slot(0, 0, true, ShellComposition.Group.CENTER),
                new ShellComponentLayout.Slot(48, 48, false, ShellComposition.Group.END));
        assertArrayEquals(new int[] {400, 0, 48}, ShellComponentLayout.resolve(slots, 600).lengths());
        assertArrayEquals(new int[] {252, 0, 48}, ShellComponentLayout.resolve(slots, 300).lengths());
    }
    @Test public void reducedAndSystemDisabledAnimationsAlwaysResolveToZero() {
        var motion = new ShellMotion(false, ShellMotion.Effect.FADE, ShellMotion.Effect.FADE, 180, 60, ShellMotion.Curve.SMOOTH, 12, .96f, true);
        assertEquals(180, motion.duration(motion.panels(), true));
        assertEquals(0, motion.duration(motion.panels(), false));
        assertEquals(0, motion.duration(ShellMotion.Effect.NONE, true));
        assertEquals(0, new ShellMotion(true, motion.panels(), motion.taskbar(), 180, 60, motion.curve(), 12, .96f, true).duration(motion.panels(), true));
    }
    @Test public void componentIdentityIsUniqueAcrossPanelsAndSpacersAreRepeatable() throws Exception {
        var theme = ShellAppearanceJson.parse("""
            {"composition":{"panels":[
              {"id":"dock","components":[{"type":"start"},{"type":"tasks"},{"type":"spacer"}]},
              {"id":"status","edge":"top","components":[{"type":"clock"},{"type":"spacer"}]}]}}
            """);
        assertEquals("dock", theme.composition().panelFor(ShellComposition.Kind.START).id());
        assertEquals(ShellPanel.Edge.TOP, theme.composition().panelFor(ShellComposition.Kind.CLOCK).edge());
        assertEquals(theme, ShellAppearanceJson.parse(ShellAppearanceJson.encode(theme).toString()));
        invalid("""
            {"composition":{"panels":[{"id":"a","components":[{"type":"start"}]},
            {"id":"b","components":[{"type":"start"}]}]}}
            """, "/composition/panels/1/components/0/type");
        invalid("""
            {"composition":{"panels":[{"id":"a","components":[{"type":"start"}]},
            {"id":"a","components":[{"type":"clock"}]}]}}
            """, "/composition/panels/1/id");
    }
    @Test public void resourcesAreTypedBundleReferencesNeverExternalPaths() throws Exception {
        var value = ShellAppearanceJson.parse("""
            {"resources":{"iconAssets":{"desktop":"icons/desktop.png"},"font":"fonts/body.ttf","wallpaper":"wallpapers/scene.webp"}}
            """);
        assertTrue(value.resources().hasAssets());
        assertEquals(value, ShellAppearanceJson.parse(ShellAppearanceJson.encode(value).toString()));
        invalid("{\"resources\":{\"wallpaper\":\"../../image.png\"}}", "/resources/wallpaper");
        invalid("{\"resources\":{\"font\":\"https://site/font.ttf\"}}", "/resources/font");
        invalid("{\"resources\":{\"bundle\":\"not-a-digest\"}}", "/resources/bundle");
    }
    private static void invalid(String document, String path) {
        Exception error = assertThrows(Exception.class, () -> ShellAppearanceJson.parse(document));
        assertTrue(error.getMessage(), error.getMessage().startsWith(path + ":"));
    }
}
